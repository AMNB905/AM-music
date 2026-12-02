package com.am.music.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.am.music.AppContainer
import com.am.music.data.model.OnlinePlatform
import com.am.music.data.model.Song
import com.am.music.data.online.DiscoverFeed
import com.am.music.data.online.OnlinePlaylist
import com.am.music.playback.PlaybackState
import com.am.music.ui.components.PlaybackPending
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 搜索结果按音源分组：一次搜索两个平台都返回，界面分区展示并标出来源。 */
data class SearchGroup(
    val platform: OnlinePlatform,
    val songs: List<Song>,
)

data class OnlineUiState(
    val platform: OnlinePlatform = OnlinePlatform.QQ,
    val query: String = "",
    val hotKeywords: List<String> = emptyList(),
    val searchHistory: List<String> = emptyList(),
    val playlists: List<OnlinePlaylist> = emptyList(),
    val dailySongs: List<Song> = emptyList(),
    val openedPlaylist: OnlinePlaylist? = null,
    /** 搜索结果按音源分组；[songs] 是它们的顺序展开，播放下标都以它为准。 */
    val searchGroups: List<SearchGroup> = emptyList(),
    val songs: List<Song> = emptyList(),
    val isSearching: Boolean = false,
    /** 已经有内容在显示、后台还在刷新（此时不该盖骨架屏）。 */
    val isRefreshing: Boolean = false,
    val isResolving: Boolean = false,
    val reachable: Boolean? = null,
    val message: String? = null,
)

class OnlineMusicViewModel(private val container: AppContainer) : ViewModel() {

    private val repository = container.onlineMusicRepository

    /** 每个音源各自一份发现页数据：切回上一个音源时不重新等接口。 */
    private val discoverByPlatform = mutableMapOf<OnlinePlatform, DiscoverFeed>()

    /** 关键词 → 两个平台的结果。同一个词再搜、或切音源重看结果，都不必重新请求。 */
    private val searchByKeyword = mutableMapOf<String, List<SearchGroup>>()

    /** 正在跑的那次搜索；新搜索先取消它，避免旧结果回写。 */
    private var searchJob: Job? = null

    private val _uiState = MutableStateFlow(
        OnlineUiState(searchHistory = container.searchHistoryRepository.recent())
    )
    val uiState: StateFlow<OnlineUiState> = _uiState.asStateFlow()

    // ── 汽水推荐流：点入口直接起播进播放页，播到队尾自动续下一批 ──
    private var feedActive = false
    private val feedSongs = mutableListOf<Song>()
    private var feedInFlight = false

    init {
        loadDiscover(OnlinePlatform.QQ)
        viewModelScope.launch {
            container.playbackManager.state.collect { feedContinuation(it) }
        }
    }

    /**
     * 汽水推荐入口：拉第一批推荐歌 → 整条入队起播 → 回调打开播放页。
     * 不再有独立的推荐流页面；续载由 [feedContinuation] 在队尾前补齐。
     */
    fun startQishuiFeed(onReady: () -> Unit) {
        if (feedInFlight) return
        feedInFlight = true
        viewModelScope.launch {
            val songs = fetchFeed(emptyList(), 1)
            feedInFlight = false
            if (songs.isNullOrEmpty()) {
                _uiState.update { it.copy(message = "推荐流暂时取不到，检查网络") }
                return@launch
            }
            feedActive = true
            feedSongs.clear()
            feedSongs.addAll(songs)
            container.playbackManager.playContext(songs, 0)
            onReady()
        }
    }

    /** 队列上下文被换掉（用户去播别的歌）就退出推荐续载。 */
    private fun feedContinuation(state: PlaybackState) {
        if (!feedActive) return
        val current = state.currentSong
        if (current != null && feedSongs.none { it.key == current.key }) {
            feedActive = false
            feedSongs.clear()
            return
        }
        val remaining = state.queue.size - state.currentIndex - 1
        if (remaining > PREFETCH_THRESHOLD || feedInFlight) return
        feedInFlight = true
        viewModelScope.launch {
            val added = fetchFeed(feedSongs.map { it.id }, feedSongs.size / FEED_BATCH + 1)
            feedInFlight = false
            if (!added.isNullOrEmpty()) {
                feedSongs.addAll(added)
                container.playbackManager.playNextAll(added)
            }
        }
    }

    private suspend fun fetchFeed(played: List<String>, session: Int): List<Song>? {
        var result: List<Song>? = null
        repeat(INITIAL_ATTEMPTS) { attempt ->
            result = runCatching { repository.feedSongs(played, session) }.getOrNull()
            if (result != null) return@repeat
            if (attempt < INITIAL_ATTEMPTS - 1) delay(RETRY_DELAY_MS * (attempt + 1))
        }
        return result
    }

    fun onQueryChange(value: String) {
        _uiState.update { it.copy(query = value) }
    }

    /**
     * 切音源：**先渲染，不等待**。
     *
     * 顺序是「内存里这个音源的那一份 → 磁盘快照 → 后台刷新」，三档都不发请求，
     * 所以页签是按下去立刻换内容；网络刷新在后台悄悄进行，回来了再替换。
     */
    fun switchPlatform(platform: OnlinePlatform) {
        if (platform == _uiState.value.platform) return
        val cached = discoverByPlatform[platform]
        _uiState.update {
            it.copy(
                platform = platform,
                hotKeywords = cached?.hotKeywords ?: emptyList(),
                playlists = cached?.playlists ?: emptyList(),
                dailySongs = cached?.dailySongs ?: emptyList(),
                reachable = cached?.reachable,
                isRefreshing = true,
                message = null,
                // 搜索结果按新音源重排，不发新请求
                searchGroups = reorder(_uiState.value.searchGroups, platform),
                songs = flatten(reorder(_uiState.value.searchGroups, platform)),
            )
        }
        // 内存里没有这份，就先读盘（只读磁盘，不碰网络）
        if (cached == null) {
            viewModelScope.launch {
                val snapshot = runCatching { repository.discoverSnapshot(platform, DAILY_LIMIT) }.getOrNull()
                if (snapshot != null && _uiState.value.platform == platform && discoverByPlatform[platform] == null) {
                    applyDiscover(platform, snapshot, refreshing = true)
                }
            }
        }
        loadDiscover(platform, forceRefresh = false, showSkeleton = false)
    }

    fun search() {
        val keyword = _uiState.value.query.trim()
        if (keyword.isEmpty()) return
        val platform = _uiState.value.platform
        val memo = searchByKeyword[keyword]
        // 新搜索立刻顶掉上一次：旧请求即使已经发出也不许再回写状态，
        // 否则「改词之后搜不动」「isSearching 卡在 true」都会在这里发生。
        searchJob?.cancel()
        if (memo != null) {
            // 搜过的词直接出结果（含两个音源），不再等一次网络
            val history = container.searchHistoryRepository.push(keyword)
            _uiState.update {
                it.copy(
                    isSearching = false,
                    message = null,
                    openedPlaylist = null,
                    searchHistory = history,
                    searchGroups = reorder(memo, platform),
                    songs = flatten(reorder(memo, platform)),
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                isSearching = true,
                message = null,
                openedPlaylist = null,
                searchGroups = emptyList(),
                songs = emptyList(),
            )
        }
        searchJob = viewModelScope.launch {
            val outcome = searchBothPlatforms(keyword)
            if (_uiState.value.query.trim() != keyword) return@launch
            val ordered = reorder(outcome.groups, _uiState.value.platform)
            val total = ordered.sumOf { it.songs.size }
            // 请求失败和「真的没有这首歌」是两件事：失败的词不写缓存，
            // 不然弱网抖一次，这个词在这次进程里就永远「查无此歌」了。
            if (outcome.anySuccess) searchByKeyword[keyword] = outcome.groups
            val history = if (total > 0) container.searchHistoryRepository.push(keyword) else _uiState.value.searchHistory
            _uiState.update {
                it.copy(
                    isSearching = false,
                    searchGroups = ordered,
                    songs = flatten(ordered),
                    searchHistory = history,
                    message = when {
                        total > 0 -> null
                        !outcome.anySuccess -> "网络不稳，点重试"
                        else -> "没找到「$keyword」，换个词"
                    },
                )
            }
        }
    }

    /** 清空搜索框：结果、提示、请求一起收掉，不要留着上一次的搜索结果和骨架。 */
    fun resetSearch() {
        searchJob?.cancel()
        _uiState.update {
            it.copy(
                query = "",
                isSearching = false,
                searchGroups = emptyList(),
                songs = emptyList(),
                message = null,
            )
        }
    }

    /** 两个音源并行搜，谁都慢都不拖累另一个；一个为空也照常显示另一个的结果。 */
    private data class SearchOutcome(val groups: List<SearchGroup>, val anySuccess: Boolean)

    private suspend fun searchBothPlatforms(keyword: String): SearchOutcome = coroutineScope {
        val results = OnlinePlatform.entries.map { platform ->
            async { platform to runCatching { repository.search(keyword, platform) } }
        }.awaitAll()
        val groups = results.mapNotNull { (platform, result) ->
            result.getOrNull()?.takeIf { it.isNotEmpty() }?.let { SearchGroup(platform, it) }
        }
        // 只要有一个源真的回了（哪怕是空列表），这次搜索就算「成功」；
        // 两个源都抛异常才是网络/接口失败。
        SearchOutcome(groups, results.any { it.second.isSuccess })
    }

    /** 选中的音源排前面，另一源跟在后面；两个都没内容时保持空。 */
    private fun reorder(groups: List<SearchGroup>, platform: OnlinePlatform): List<SearchGroup> =
        groups.sortedBy { if (it.platform == platform) 0 else 1 }

    private fun flatten(groups: List<SearchGroup>): List<Song> = groups.flatMap { it.songs }

    fun clearSearchHistory() {
        _uiState.update { it.copy(searchHistory = container.searchHistoryRepository.clear()) }
    }

    fun removeSearchHistory(keyword: String) {
        _uiState.update { it.copy(searchHistory = container.searchHistoryRepository.remove(keyword)) }
    }

    fun searchKeyword(keyword: String) {
        _uiState.update { it.copy(query = keyword) }
        search()
    }

    /**
     * 打开歌单：**先给快照，再让后台刷新**。
     *
     * 大歌单（实测 481 首）一次要几秒，而「刚刚打开过」再点开应该立刻看到列表；
     * 抽屉里的骨架只在真的没有快照时出现。
     */
    fun openPlaylist(playlist: OnlinePlaylist) {
        _uiState.update {
            it.copy(
                openedPlaylist = playlist,
                songs = emptyList(),
                isSearching = true,
                message = null,
            )
        }
        viewModelScope.launch {
            val snapshot = runCatching {
                repository.playlistSongsSnapshot(playlist.id, playlist.platform)
            }.getOrNull()
            if (snapshot != null && _uiState.value.openedPlaylist?.id == playlist.id) {
                _uiState.update { it.copy(songs = snapshot.distinctBy { it.key }, isSearching = false) }
            }
            val songs = runCatching {
                repository.playlistSongs(playlist.id, playlist.platform)
            }.getOrDefault(emptyList())
            if (_uiState.value.openedPlaylist?.id != playlist.id) return@launch
            _uiState.update {
                it.copy(
                    // 同一个歌单里同一首出现两次（或分页/快照与最新结果拼在一起）时，
                    // 列表的 key 会撞：LazyColumn 直接抛 IllegalArgumentException。
                    // 这里按 key 去重，顺带让「N 首」的数字与真实行数一致。
                    songs = songs.ifEmpty { snapshot.orEmpty() }.distinctBy { it.key },
                    isSearching = false,
                    message = when {
                        songs.isEmpty() && snapshot == null -> "歌单暂时取不到歌曲"
                        songs.size == playlist.trackCount -> null
                        playlist.trackCount > 0 && songs.size < playlist.trackCount ->
                            "只拿到 ${songs.size} 首（标 ${playlist.trackCount} 首）"
                        else -> null
                    },
                )
            }
        }
    }

    fun closePlaylist() {
        _uiState.update { it.copy(openedPlaylist = null, songs = emptyList(), message = null) }
    }

    /** 用户手动刷新（推荐歌单那一行的「刷新」）：只有这里会强制打接口。 */
    fun refreshDiscover() {
        loadDiscover(_uiState.value.platform, forceRefresh = true, showSkeleton = false)
    }

    /**
     * 播放：只解析被点的那一首，立刻出声；后面的曲目由播放队列按需补（一次一首）。
     * 之前是「整窗 60 首解析完再播」，要等十几秒才出声音。
     */
    fun playAt(index: Int) {
        val state = _uiState.value
        if (index !in state.songs.indices || state.isResolving) return
        feedActive = false
        feedSongs.clear()
        val song = state.songs[index]
        viewModelScope.launch {
            _uiState.update { it.copy(isResolving = true, message = null) }
            PlaybackPending.set(song)
            val resolved = try {
                runCatching { repository.resolve(song) }.getOrNull()
            } finally {
                _uiState.update { it.copy(isResolving = false) }
                PlaybackPending.set(null)
            }
            if (resolved == null) {
                _uiState.update {
                    it.copy(message = "放不了：可能没有版权或需要 VIP")
                }
                return@launch
            }
            container.playbackManager.playContext(state.songs, index, resolved)
        }
    }

    fun playAll() {
        if (_uiState.value.songs.isEmpty()) return
        playAt(0)
    }

    fun retry() {
        val state = _uiState.value
        val playlist = state.openedPlaylist
        when {
            playlist != null -> openPlaylist(playlist)
            state.query.isNotBlank() -> search()
            else -> loadDiscover(state.platform, forceRefresh = true)
        }
    }

    /**
     * 发现页取数：**先盘后网**。
     *
     * 1. 内存里这个音源的那一份（切回来的场景，零延迟）；
     * 2. 磁盘快照（冷启动场景，读几十 KB 的 JSON，几十毫秒）；
     * 3. 最后才发请求，而且每个进程只会真拉一次（接口层的「本进程已 fresh」）。
     *
     * 有内容时不显示骨架屏，只在顶部留一条细进度线，避免「明明有内容却闪一下空页」。
     */
    private fun loadDiscover(
        platform: OnlinePlatform,
        forceRefresh: Boolean = false,
        showSkeleton: Boolean = true,
    ) {
        val hasContent = discoverByPlatform[platform]?.isEmpty == false
        _uiState.update {
            it.copy(
                platform = platform,
                isSearching = showSkeleton && !hasContent,
                isRefreshing = hasContent || it.playlists.isNotEmpty(),
                message = null,
            )
        }
        viewModelScope.launch {
            // 汽水只有搜索，没有榜单/每日/歌单这些发现页内容——探活即可，
            // 不能因为「发现内容为空」误报「音源挂了」。
            if (platform == OnlinePlatform.QISHUI) {
                val reachable = runCatching { repository.health(platform) }.getOrDefault(false)
                _uiState.update {
                    if (it.platform == platform) {
                        it.copy(reachable = reachable, isSearching = false, isRefreshing = false)
                    } else {
                        it
                    }
                }
                discoverByPlatform[platform] = DiscoverFeed(reachable = reachable)
                return@launch
            }
            if (!hasContent) {
                val snapshot = runCatching { repository.discoverSnapshot(platform, DAILY_LIMIT) }.getOrNull()
                if (snapshot != null && _uiState.value.platform == platform) {
                    applyDiscover(platform, snapshot, refreshing = true)
                }
            }
            val fresh = runCatching {
                repository.discover(platform, DAILY_LIMIT, forceRefresh)
            }.getOrNull()
            if (fresh == null || fresh.isEmpty) {
                _uiState.update {
                    if (it.platform == platform && it.playlists.isEmpty() && it.dailySongs.isEmpty()) {
                        it.copy(isSearching = false, isRefreshing = false, message = "音源暂时挂了，稍后再试")
                    } else {
                        it.copy(isSearching = false, isRefreshing = false)
                    }
                }
                return@launch
            }
            discoverByPlatform[platform] = fresh
            applyDiscover(platform, fresh, refreshing = false)
        }
    }

    private fun applyDiscover(platform: OnlinePlatform, feed: DiscoverFeed, refreshing: Boolean) {
        _uiState.update {
            if (it.platform != platform) return@update it
            it.copy(
                hotKeywords = feed.hotKeywords,
                playlists = feed.playlists,
                dailySongs = feed.dailySongs,
                reachable = feed.reachable ?: it.reachable,
                isSearching = false,
                isRefreshing = refreshing,
                message = if (feed.isEmpty) "音源暂时挂了，稍后再试" else null,
            )
        }
    }

    private companion object {
        /** 每日推荐一次要 30 首，够铺 10 行三列封面。 */
        const val DAILY_LIMIT = 30

        /** 推荐流每轮 6 首；剩余 ≤3 首续下一轮；首屏失败自动重试 3 次。 */
        const val FEED_BATCH = 6
        const val PREFETCH_THRESHOLD = 3
        const val INITIAL_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 1200L
    }
}
