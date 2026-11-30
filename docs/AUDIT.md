# 全应用审计（0.6.99）

一次把「缺什么、逻辑哪里不对、哪些重复了」摊开过一遍。下面只写结论和处置。

## 一、已修的重复实现

| 位置 | 问题 | 处置 |
| --- | --- | --- |
| `ui/online/OnlineMusicScreen.kt` / `ui/local/LocalMusicScreen.kt` | 两个私有搜索框逐行近似复制，只有回车行为不同 | 合并为 `ui/components/SearchField.kt`，`onSearch = null` 表示边输边筛 |
| `ui/settings/SettingsScreen.kt` | `Chip` 是 internal，别的包想用拿不到 | 迁到 `ui/components/Chip.kt`，顺手补上按下反馈 |
| `ui/settings/SettingsScreen.kt` | 定时关闭弹窗只有设置页能开 | 迁到 `ui/components/SleepTimerDialog.kt`，播放页 ⋯ 菜单同源复用 |
| `ui/player/PlayerScreen.kt` | ⋯ 菜单里「播放队列」与播放条右侧队列图标重复 | 删菜单项，只留图标入口 |

## 二、已补的功能缺口

- **倍速播放**：`PlaybackState.speed` + `PlaybackManager.setSpeed / cycleSpeed`（0.75 / 1.0 / 1.25 / 1.5 / 2.0 五档轮转），写入 `playback_settings` 的 `speed`，重连与切歌都保持。入口在播放页 ⋯ 菜单，显示当前档位。
- **播放页定时关闭入口**：睡前不用退出播放页去翻设置，和设置页是同一个弹窗、同一份 `SleepTimer`。

## 三、查过但确认没问题的地方

- **列表项动画**：在线 / 本地 / 榜单 / 歌单详情 / 队列 / 喜欢 / 最近都用了 `animateItem`，没有漏的。
- **本地页排序**：`添加顺序 / 歌名 / 艺人 / 时长` 四档，选择会被记住。
- **歌单重命名 / 删除**：都在歌单页 ⋯ 里，不是缺口。
- **队列单曲移除、下一首播放插队**：`QueueScreen` 与 `SongActionsDialog` 都有。
- **队列推进**：`next()` 环绕、`previous()` 3 秒内回到本首、`onWindowEnded()` 按播放模式分流，三条路径都有终态，不会卡死。
- **播放页回封面**：手势（下滑 >96dp 或轻点空白），切换按钮已删，不需要再加。

## 四、验证过但不打算做的方向

- **搜索历史**：属于新增数据模型 + 存储 + UI 三层，收益不如先把上面这些对齐，留到后面单独一轮。
- **本地批量全选**：本地页按歌单选 / 全选下载已经能做，批量删除不属于高频路径。
- **通知栏进度条细粒度刷新**：系统媒体通知自身有刷新节流，再压频率反而会让进度跳格。

## 五、仍然待拆的大文件（见 ARCHITECTURE.md）

`DynamicIslandService`(1356 行) / `SettingsScreen`(约 740 行，本轮减 48 行) / `PlaybackManager`(约 828 行，本轮加 24 行)。

## 0.7.3 崩溃隐患复查

延续 0.7.2「列表 key 重复」那类，把同一族（key 冲突 / 索引越界 / 区间反转）全量扫了一遍：

| 位置 | 隐患 | 处理 |
| --- | --- | --- |
| `MusicApi.parseToplist` | 榜单行用 `song.key` 当 LazyColumn 行 key，上游返回同名曲两次即崩 | 解析时就 `distinctBy { it.key }` |
| `MusicApi.parseHotQq / parseHotNetease` | 热门搜索用词本身当 key，重复热词会撞 key | `distinct()` |
| `PlaylistDetailViewModel.moveSong` | `add(to, removeAt(from))` 无越界检查，拖动手势的旧索引可能超过当前长度 | 先校验 `from / to`，`to` 再 `coerceIn(0, size)` |
| `PlaybackManager.moveInQueue` | `to` 只允许 `indices`，`playNext` 在「当前是最后一首」时插到队尾被静默丢弃（不崩但功能哑） | 放开为 `0..size`，插入时再收敛 |
| `DynamicIslandService.clampIntoScreen` | 分屏/小窗下视图比屏幕还宽时 `coerceIn(0, sw - vw)` 区间反转 → IllegalArgumentException | 两端 `coerceAtLeast` 兜底 |
| `FloatingLyricsService` 恢复 y 坐标 | 同上，`screenHeight - 60dp` 区间可能反转 | `coerceAtLeast(0)` |

查过、确认没问题的：`playContext` 空列表早返回；`previous/next` 前有 `isEmpty` 判断；`removeFromQueue / dropVirtual` 都先 `index !in virtual.indices` 返回；`PlaybackSnapshotter.trim` 的 `subList` 起止都夹过；`RecentScreen` 的 key 依赖 `RecentSongEntity`（`@PrimaryKey songId`）天然去重；`PendingIntent` 带 `FLAG_IMMUTABLE`；前台服务是 media3 `MediaSessionService` + `mediaPlayback` 类型（清单已声明）。

## 0.7.4 崩溃现场可定位 + 空列表防护

崩溃栈被混淆后只剩「崩了」，不知道「在哪儿崩的」。这一版补两件事：

1. **崩溃面包屑**：`last_crash.txt` 头部新增 `页面: <路由> · <最后动作>`；路由由 NavHost 的 back stack 实时写入，关键动作（点播放条队列胶囊、队列自动定位、切榜单）记一条备注。下次截图就能直接对上页面。
2. **Index 0 out of bounds for length 0 这类的空列表防护**：
   - 每日推荐 `HorizontalPager`：`pageCount = 0` 的 PagerState 在布局期会去取第 0 页 → 空列表直接不组 pager，页数至少 1，自动翻页 `runCatching` 兜住
   - 频谱条 `onDraw`：`w / bars.size`，空数组时除零 → 先判空返回
   - 歌词：空句（LRC 空行）不预排版、不计算扫光区（`TextLayout` 对空串没有行）

## 0.7.5 榜单页 Index 0 out of bounds 的修法

崩溃面包屑定位到 `ranking · 榜单 QQ音乐·飙升榜`，栈是 `ArrayList.get(0)`（长度 0）在重组帧里。
榜单页里唯一「按下标去取另一个数组」的写法，是 0.7.3 加的行 key 兜底：

```kotlin
val rankKeys = remember(songs) { songs.stableKeys { it.key } }
itemsIndexed(songs, key = { i, _ -> rankKeys[i] })
```

key 数组和曲目列表是两份数据，只靠下标对齐；LazyList 的 prefetch / 复用一旦拿着
上一份快照的下标来问 key，`rankKeys[0]` 就撞进一个空数组。修法是把二者绑成一条记录
（`List.keyedRows()`，返回 `List<Pair<String, T>>`），取行 key 时永远取行自己的，
结构上不存在跨列表取值。队列页、歌单详情页同样换掉。

## 0.7.6 歌词过渡 / 歌单骨架 / 封面懒加载

- **歌词换歌过渡**：`PlayerLyricsStage` 的 Loading / NotFound / Ready 三态外包一层 `AnimatedContent`，
  `contentKey` 用「状态 + 当前曲目 key」——换歌才会重放（淡出 170ms，新内容从下方 1/8 处淡入，
  撞上 `Motion.SWAP`），同一首歌里歌词行变化不重放，不会整块闪。
- **歌单页骨架**：`PlaylistsUiState.isLoading` 默认 true，第一次读到库就置 false；这段时间铺 6 块
  `PosterSkeleton`（方版封面 + 两行字，入场节奏与真格子一致），不再先闪一屏「还没歌单」。
- **封面懒加载**：`AlbumArt` 的小缩略图（<120dp）不再为每一行预下载原图（`CoverCache` 只认已缓存），
  没缓存交给 Coil 现场按显示尺寸拉；同时 `ImageRequest.size(px, px)` + `memoryCacheKey`，
  解码只到显示尺寸（×2 高分屏），滚动时省内存也不卡。

## 0.7.7 歌单内搜索

- 入口：歌单页顶栏新增搜索按钮（有歌才出现），展开后变成「关闭」；搜索条从标题栏下 `expandVertically + fadeIn` 展开，收起反向。
- 交互：展开 80ms 后自动要焦点弹键盘；边打边筛，120ms 防抖 + `Dispatchers.Default` 后台算，700 首不卡输入。
- 动画：筛选结果用原有的 `animateItem`（位移动画 + 280ms 淡入 / 170ms 淡出）；计数行 `AnimatedContent` 淡换；无结果换成 `EmptyState`。
- 加载动画：后台筛选期间一条 1dp 细线扫过（占位固定，只做 alpha 进出，不会把列表顶一下）；歌单首次读库仍是骨架 + 提示。
- 视觉对齐：复用全 App 唯一的 `SearchField`（24dp 页边距、2dp 圆角、surfaceVariant 55% 底），与在线页 / 本地页完全同款。
- 搜索态行为：拖动手柄隐藏（筛选下标 ≠ 歌单真实位置，避免拖错）；点结果按「筛选结果」起播，前后首即结果相邻曲。
- 测试：`ui/playlists/PlaylistSearch.kt` 只放纯函数（`searchTokens` / `matchesTokens` / `filterSongs`），
  `app/src/test/.../PlaylistSearchTest.kt` 8 个用例覆盖空查询、歌名/歌手/专辑、大小写、多关键词 AND、
  多余空格、全角空格、无结果；`gradle :app:testReleaseUnitTest` 全绿（20 tests, 0 fail）。

## 0.7.8 动效补齐（弹窗 / 识曲 / 状态置换 / 图片落位）

先做体检再做补：全仓扫了一遍 `AnimatedContent / Crossfade / animateItem / animate*AsState`，
页面转场、队列拖动、播放页封面与歌词、底部浮岛这些早就成型的没有动，
只补真正缺的，并且抽两个共用件避免各写一套。

**新增共用件**
- `ui/components/PhaseTransition.kt`
  - `PhaseTransition`：加载中 / 空 / 有内容 / 失败 四态之间统一置换——新内容淡入 + 从下方推 1/14 屏，旧内容更快收走，高度变化走 `Motion.settle()`，列表是「长」出来的。
  - `FadingImage`：图片解码完再淡入（300ms）+ 0.97 → 1 的轻缩放。全 App 的封面 / 头像 / 相册缩略图共用一份落位手感。

**逐模块**
- 歌单墙：骨架块接 `animateItem(fadeOutSpec)`，读库完成时淡出而不是被真格子顶掉；`PosterSkeleton` 加 `modifier` 参数。
- 本地：权限 / 扫库 / 空 / 列表 四态走 `PhaseTransition`（原来 `when` 硬切，扫完整屏闪一下）。
- 歌单详情、添加歌曲：同上；添加行首次出现带 `animateItem` 淡入。
- 队列：底部「回到正在播」改为真的从底部顶出 / 退回（`pillAlpha` + `pillLift` 两条 `animateFloatAsState`，隐藏时禁用点击）；空队列 ↔ 列表 `PhaseTransition`；顶部「空 / N 首」`AnimatedContent` 淡换。
- 小播放器：`12/700` 序号改「翻牌」——旧数字上滑走、新数字下滑来，总数不动。
- 识曲：录音外圈按真实秒数平滑生长（`animateFloatAsState` 900ms）；录音中真实呼吸光圈（停止即熄）；阶段文字与秒数 `AnimatedContent`；录音块 / 结果块 / 多结果块换场。
- 弹窗：下载（每档状态文字淡换、进度线撑开/收回、进度插值 420ms）；应用更新（各阶段淡换）；相似歌曲 / 歌曲资料（骨架 → 内容置换，结果行 `animateItem`）。
- `Chip`：底色 / 字色 200ms 渐变 + 选中轻弹。
- 封面选择器：修掉「查相册时先闪一句『相册里没有图片』」——初始值改 `null` 表加载态，补骨架；缩略图走 `FadingImage`。
- 在线页：连接状态圆点在「检测中」缓慢呼吸（真实探测状态，非装饰），「检测中 → 已连接」淡换；每日推荐 / 歌单卡封面 `FadingImage`。
- 歌词页衬底、设置页作者头像：`FadingImage`。
- `SongItem`：正在播那首的标题颜色 260ms 渐变（原来一帧换色）。
- 收藏页回执条：`AnimatedVisibility` 压开 / 收拢。

**验证**
- `:app:compileReleaseKotlin` 通过；`gradle :app:testReleaseUnitTest` 20 tests / 0 failures。
- 签名指纹 `33a8bef9…`，`aapt2` 核对 `versionCode=121 / versionName=0.7.8`。

**审查结论（与 0.7.8 并行）**
- 另起一份全 App 体验审查（8 模块 135 条），一页结论里 P0 是：列表 key 去 `@$i` 下标、时间/进度/计数改插值、
  四态置换、弹窗浮层动画、灵动岛频谱接真实振幅。0.7.8 已覆盖「四态置换」与部分弹窗 / 图片落位；
  其余按补丁分批合入，不在这一版。

## 0.7.9（122）：全 App 体检后的第一批修复

体检两份（逻辑 40 条 / 动效 135 条）合并后，先修「用户会踩到」的那批，不加功能。

**数据与搜索**
- 设置页会删东西的清理加确认：`已下载 · 清理`、`一键清理` 先问一句，写清删什么、多少 MB、能不能恢复；`一键清理` 副标题补上「榜单/推荐快照」。
- 搜索守卫改成「Job 化」：新搜索取消旧请求，改词不再被 `isSearching` 卡死，也不再出现骨架常驻。
- 请求失败不再被当成「没结果」写进内存缓存；失败的词提示「网络不稳，点重试再搜一次」，重试会真的重新联网。搜索历史只在有结果时记录。
- 清空搜索框同时清结果/提示/骨架（`resetSearch()`），不再回发现页还挂着上一次结果。
- 结果出来之后，搜索框右侧保留可点的「搜索」，和清空 × 并存。

**播放内核**
- `playContext` 去重后的窗口下标改为 `base`：本地「下载区 + 本机区」同 key 两行时，点第二行起播不再出现上一首/下一首落在当前曲。
- 断网/重连失败后自动退避重试（6s / 12s / 18s，三次），网络回来自己接上；换歌或手动切歌会取消。
- 队列落盘上限 120 → 2000，「当前前 40 + 后 80」的截断不再发生；同时修掉「同队列内切歌只写位置、不写当前下标」导致重启接着放错那首的问题（`KEY_INDEX` 现在按下标变化写）。
- 定时关闭改为按墙钟截止时间算（`SystemClock.elapsedRealtime()`），Doze/后台冻结不再把 30 分钟拖成 40 分钟。
- 切音质后不再优先播旧档缓存：在线只认当前档，离线兜底才回退任意档。

**体验与一致性**
- 权限被永久拒绝：点「授予」不再毫无反应，弹一句说明 + 一键跳应用设置。
- 公告与 SOFT（普通）更新不再同屏叠两层弹窗，更新先展示。
- 歌单墙「我喜欢的音乐 / 最近播放」计数改成数解析后的列表，和点进去的行数一致。
- 歌单封面解码/抽帧失败不再静默取消，提示「换一张」并保留选择器。
- 歌单内搜索时「全部播放」改文案「播放这 N 首」，说的是它真正会播的范围。
- 小播放器换歌时封面进过渡（之前文字在动、封面瞬换）。
- 播放页清屏模式改为淡入/淡出覆盖，不再整页硬切。

**验证**
- `:app:compileReleaseKotlin` 通过；`testDebugUnitTest` 20 个单测全绿。
- 签名指纹 `33a8bef9…`；`aapt2` 核对 `versionCode=122 / versionName=0.7.9`。
- 安装包 `AMMusic-0.7.9-122.apk`（2,887,259 B）
- SHA-256：`dc8b6dc376dcff7d34c2d9e2b81416600248d6cdc155e1638e12bbf3eed384d5`

## 0.7.10（123）：把 0.7.9 声明「故意没动」的那批做完

这一版不加新功能，只补上一版留口子的修复项；顺手把「顺序播放」补成第四种模式。

**下载与存储**
- 删掉正在播的那首的下载文件，不再等下一次点播才报错：`DownloadsRepository.delete/clearAll` 删完行回传 songKey，`PlaybackManager.onDownloadFileRemoved` 一看当前曲的本地文件真没了，就提示并 `recover`，同时把 `localPath / downloadedQuality` 清空，改走联网。
- chunked 下载（服务端不给 Content-Length）不再可能落一个「字节读完了但音频是半截」的文件：长度未知时用 `MediaMetadataRetriever` 读时长、并要求 ≥50KB，读不出就判失败、删 `.part`、提示重试。
- 取消与双击的竞态：读循环结束再确认 `selfJob` 还活着，不活就删 `.part` 直接返回；`download()` 改成 LAZY 启动、先把 job 放进 `jobs[id]` 再 `start()`，同一首连点两次不会两个协程写同一个 `.part`。
- 「已下载」占用体积改为按真实文件 `length` 累加，不再拿数据库里记的字节数（删了文件、换了音质都会虚高）。

**队列**
- 删当前那一首：先按旧坐标摘窗口项 → 重排虚拟队列 → 按 key 重建窗口 → 再判断当前曲还在不在，在就 seek、不在就 `jumpTo`，不再出现「删完停在同一首的上一首」。
- 删歌给了 4 秒撤销：底部浮一条「已移出「标题」· 撤销」，撤销按原位置 `insertIntoQueue` 插回；和「回到正在播」浮条互斥，不会叠两层。
- 兜底恢复（`restoreLastSession` 异步签链）加 `jumpToken` 快照，签链回来时用户已经自己点了歌就不覆盖；签不出来提示「上次这首歌没恢复出来，点一首重新开始」。

**播放**
- 新增第四种播放模式「顺序播放」（列表循环 → 单曲 → 随机 → 顺序）：最后一首放完不回头；顺序模式下按播放键是重播当前这首；从随机切回顺序会和列表循环一样恢复原顺序，不保留洗牌结果。
- 系统/耳机「下一首 / 上一首」接进 `MediaSession.Callback.onPlayerCommandRequest`，走我们自己的队列推进（随机、单曲、顺序的语义都一致），不再由播放器自己按窗口顺序跳。
- 播放页 ⋯ 的「倍速」从「点一下换下一档」改成五档对话框（0.75 / 1 / 1.25 / 1.5 / 2，当前档打勾）。
- 「定时关闭」菜单项直接显示剩余 `m:ss`，不用点进去猜还有多久。

**歌单与入口**
- 导入歌单失败不再把输入框替掉：错误文案 + 原链接保留 + 按钮变「重试」，取消始终可用。
- 新建/重名歌单自动去重：撞名追加「 (2)」「 (3)」，不再出现两个同名歌单。
- 删歌单先清子表再删主表，不依赖外键级联是否开着。
- 同一首重复加进歌单直接返回，不再 REPLACE 把它顶到队尾。
- 底栏切页用 `saveState/restoreState`，来回切不丢滚动位置与搜索态。
- 在线页、本地页列表加 `imePadding()`，键盘弹起不再盖住正在输的框和下面几行。

**发版前的交叉审查又补了 5 处**
- 「删在播下载」的删除回调是从下载仓库的 IO 线程发出来的，直接碰 `MediaController` 会撞上 media3 的线程断言（`called from a wrong thread`）。现在回调统一 `withContext(Dispatchers.Main.immediate)` 再进播放内核，并包了一层 `runCatching`。
- 撤销条原记的是旧下标，4 秒内队列重排会插错位置：改记「原来前面那首」，撤销时按它现在的位置插回。
- 队列列表最后一行被底部浮条（回到正在播 / 撤销）压住：加 96dp 底部留白。
- 下载 job 表：旧任务收尾会把「取消后立刻重下」的新 job 从表里删掉（`jobs.remove(id)` → `remove(id, job)` 按身份删）；取消后旧协程也不再删属于新协程的 `.part`。
- 系统/耳机媒体键一次跳两首：media3 在 `onPlayerCommandRequest` 返回 0 时还会替 App 再执行一遍默认切歌。改成只接外部控制器（蓝牙/系统媒体面板），做完自己的 `next()/previous()` 后返回非 0 拦住默认执行；App 内控制器走默认路径。

**验证**
- `:app:compileReleaseKotlin` 通过；`testDebugUnitTest` 20 个单测 / 0 失败；`:app:assembleRelease` 成功。
- 签名指纹 `33a8bef9…`；`aapt2` 核对 `versionCode=123 / versionName=0.7.10`。
- 安装包 `AMMusic-0.7.10-123.apk`（2,887,259 B）
- SHA-256：`9b6c9216ae1fff8ca69574bad9bce408a98627ce393d7fe2d38b77e7b618d8ef`

## 0.7.11（124）：两处手感动刀子——拖动脱手、切模式断一下

**队列拖动为什么会「脱手」**
- 每越过半行就调一次 `moveMediaItem` + `syncState()`，而 `syncState` 里 `isPlaying / currentPosition / duration` 全是同步 binder 调用，外加一次落盘；一次拖动要打十几轮 IPC，主线程被卡住，卡片自然追不上手指。
- 现在拖动期间只重排虚拟队列、只推 UI（`moveInQueueLocal` + `publishQueueOnly`，不碰播放器、不落盘）；松手时 `commitQueueOrder()` 用 `moveMediaItem` 就地排一次窗口，再 `syncState` 一次。
- 拖动的身份识别改用行 key（同曲重复时带 `#n`），不再用 `song.key`：以前队列里同一首出现两行会一起变成「正在拖」，手势也可能指错行。

**切播放模式为什么会「停一下再响」**
- `applyQueueOrderingForMode` 原来无论什么模式都在末尾 `rebuildWindow`：`setMediaItems(只放当前这一首)` + `prepare()` + `play()`。等于把码流丢掉重拉，在线曲目必然停半秒。
- 现在只重算虚拟坐标，用 `moveMediaItem` 把窗口就地排好（`realignWindowToQueue`），**不 setMediaItems、不 prepare**，正在播的那首不断。
- 洗牌会让窗口里那几首在新顺序里不相邻，这时只保留当前这一首（`removeMediaItem` 不打断播放），剩下的交给 `kickFill` 按新顺序补；从随机切回列表循环则窗口本来就连续，直接留用。

**顺带**
- 暂停/继续的渐隐缩短：暂停 240ms→120ms，起播不再从 0 静音爬坡，改成从 0.4 起 140ms 推到 1，按下去就有声。
- 暂停/续播按「上一次点击的意图」判，而不是按渐隐期间还停在旧值的 `isPlaying`；播放器状态一变就清掉意图，不会一直挂着。

**验证**
- `:app:compileReleaseKotlin` 通过；`testDebugUnitTest` 20 个单测 / 0 失败；`:app:assembleRelease` 成功。
- 签名指纹 `33a8bef9…`；`aapt2` 核对 `versionCode=124 / versionName=0.7.11`。
- 安装包 `AMMusic-0.7.11-124.apk`（2,887,259 B）
- SHA-256：`dc0168bab55f5b541655d60ca0c5261419192b89ff3d657c0144fa18c31dcc31`

## 0.7.12（125）：UI 文案删减

把「解释为什么 / 教怎么用」的小字砍掉，只留状态、数量、体积和错误里必须知道的下一步。不动布局、不删控件，只改字符串。

- 设置：混播、媒体岛、定时关闭、缓存四项、更新、引导、歌词校准的副标题从整句说明压成短状态；「说明：在线曲目暂不支持收藏与加入歌单」→「在线曲目暂不支持收藏」。
- 悬浮歌词 / 媒体岛：锁定、字色、位置几段说明各压到一句；提示语同步缩短。
- 队列页顶部提示去掉「长按可以拖动排序 · 拖到边缘会自动滚屏」，只留「播放中 x/y」。
- 新手引导六步的正文各压成一句，保留要点的动作，删掉「点错地方不会有反应」这类元解释。
- 识曲页：录音/粘贴/时间区间/结果页的提示全部缩短；解析阶段不再解释「平台风控可能要等十几秒」。
- 下载、定时、更新、收藏、本地、歌单、导入、榜单、最近播放、封面裁剪、相册权限的空态与说明同步精简。
- 清理确认弹窗保留「删什么、多少、能不能恢复」，去掉多余从句。

**验证**
- 构建在 Windows 本机（`C:\AM2.0`，JDK 17 + Gradle 8.13 + SDK 36）完成：`:app:compileReleaseKotlin` 通过，`:app:testDebugUnitTest` 20 个单测 / 0 失败，`:app:assembleRelease` 成功。
- 未签名包 sha256 `5f477ca8c757976cc201593bf84d88709268c5ed675a8b83f6e3ae491d5db7a1`（2,863,914 B），云主机侧重新下载比对一致后再签名。
- 签名指纹 `33a8bef9…`；`aapt2` 核对 `versionCode=125 / versionName=0.7.12`。
- 安装包 `AMMusic-0.7.12-125.apk`（2,887,259 B）
- SHA-256：`bca66ab7975b7060ab8053912bac0107af01eb44e05c957212775a8f57208a28`

## 0.7.13（126）：识曲按钮不再跳、歌词对齐改成打点、歌词缓存可按首清

**识曲页按钮高度**
- 症状：快速「开始 → 停止」，圆里的字会上下跳一格。
- 原因不在圆圈：录音计时原来是 Column 的第二行，一进录音整块变高，主文字被顶上去半行。圆圈尺寸一直是 176dp 没动过。
- 改法：主文字放进固定 48dp 的盒子；计时单独挂在圆心下方 32dp 的固定锚点，出现和消失都不参与排版。「开始 / 停止 / 识别中」三个字永远在同一高度。

**歌词手动对齐：从「长按拖一句」改成「听到就点」**
- 旧做法一把定全局——长按某句就把整份歌词平移到此刻。手指慢半拍就系统性偏，而且没有后悔药，这是「又麻烦又不准」的来源。
- 现在长按任意一句进入对齐：播放头自动退到这句前 1.4 秒开始播，每听到一句开口点一下屏幕（整片区域都是按键），点完自动退到下一句前奏。
- 点满几句取**中位数**当整体偏移，一下按歪不会带跑整份；每次打点补 180ms 的手指反应延迟。
- 面板上「−0.1 / +0.1」可继续手调，「撤销」退掉最近一笔，「完成」落库（`lyrics_mapping` 的 `calib_<key>`），「取消」原样退回。
- 跳转后 260ms 内的点击忽略：`seek` 还没落地时读到的位置是旧的，连点两下会把上一句记成这一句。
- 切回封面 / 退出播放页 = 放弃，偏移自动复原，不留「看着改了、其实没存」的假状态。

**歌词缓存：可按首勾选，也能批量**
- 设置 → 存储与缓存 → 歌词缓存，右侧由「清理」改成「管理」，进新页面 `lyrics-cache`。
- 落盘时顺手记一条身份（歌名 / 歌手），列表按最近写入排序；0.7.12 之前的老缓存只剩哈希文件名，显示为「未知曲目」，同样能删。
- 勾选任意几首 → 底部「删除已选 n 首」；顶部「全选 / 取消全选」。删的是磁盘缓存和「已对齐 / 已查逐字」标记，下次播这首重新取词；用户手工校准的偏移保留。

**验证**
- Windows 本机构建：`:app:compileReleaseKotlin` 通过，`:app:testDebugUnitTest` 20 个单测 / 0 失败，`:app:assembleRelease` 成功（4m48s）。
- 未签名包 sha256 `fbdef8e5a1985fba9b329ace33dd4797e6db843a81f4b7caa63a21fe7aa8a7a2`（2,880,298 B）。
- `aapt2` 核对 `versionCode=126 / versionName=0.7.13`。
- 未签名包传到云主机后重新下载比对一致（`fbdef8e5…`）再签名；签名指纹 `33a8bef9…`。
- 安装包 `AMMusic-0.7.13-126.apk`（2,903,643 B）
- SHA-256：`e06bcc63128418de7d05893b4815c7361e71888963049399ae789b53cb1146ce`
- Release 上传后回传下载比对一致；已删最旧的 v0.7.8，线上留 0.7.13～0.7.9 五个。

## 0.7.14 修复：进播放页必崩

**改动**
- `PlayerViewModel` 的 8 个内部状态字段（歌词行、整体偏移、验证键、逐句对齐累计等）从类中段前移到 `init` 之前。
- 原因：`init` 里的 `viewModelScope.launch` 跑在 `Dispatchers.Main.immediate`，VM 在主线程构造时不会重新分派，协程体在构造过程中就同步执行 `loadLyrics`，读到的字段还是 null → `alignDeviations.clear()` 触发 `ArrayList.clear()` 空指针，进播放页即崩（0.7.13 报障）。第二个 `launch` 里的 `baseLines.isEmpty()` 是同一个坑，一并消除。

**验证**
- Windows 本机构建：`:app:assembleRelease` 成功（9m18s，R8 minify + shrinkResources 开）。
- 未签名包 sha256 `8c403069f89f129c356dc928463b2d47fc841e8b2ec769ced6df2e7c87396b8e`（2,880,298 B）。
- `aapt2` 核对 `versionCode=127 / versionName=0.7.14`；反编译 `<init>` 核对字段 `putfield` 全部早于两次 `launch`。
- 本机 `apksigner` 签名（密钥由作者提供），证书 SHA-256 `33a8bef9…` 与更新器内校验值一致。
- 安装包 `AMMusic-0.7.14-127.apk`（2,903,653 B）
- SHA-256：`7f1f1c28f4fa998fb26160a473ce5aa7691fbcf9bc1d8a32d448083361b3ecbe`
- Release 上传后回传下载比对一致（GitHub asset digest 同为 `7f1f1c28…`）；本轮 `-SkipPrune` 未清理，线上保留 0.7.14～0.7.9 六个。


## 0.7.15（128）：接入汽水音源

**形态**：在线音乐新增第三页签「汽水」。搜索与取流走服务端 PHP（`qs/api/search`、`qs/api/url`）；服务端拿到直链后自带时效签名再给 App，App 与 QQ / 网易云一样只拿 `data.url`，不碰新密钥。解密在服务端完成并落缓存，`/api/stream` 支持 Range（拖进度、断点续传都走它）。榜单 / 每日 / 歌单 / 相似 / 资料对汽水没有入口；歌词按暂无处理，跨源补时只在 QQ / 网易云之间做。汽水页签只探活不误报「音源挂了」。

**Secrets 路径表**：追加 `p26=qs/api/search`、`p27=qs/api/url`、`p28=qs/api/health`，整表重加密替换（回验逐字一致）。

**验证**
- `:app:assembleRelease` 通过；`testDebugUnitTest` 全绿。
- 签名指纹 `33a8bef9…`；`versionCode=128 / versionName=0.7.15`。
- 安装包 `AMMusic-0.7.15-128.apk`（2,903,643 B）
- SHA-256：`fd61b14a6aff545c8ea7d92e84094c51ec59862fe8b4039ae3282a94ba347ab7`
