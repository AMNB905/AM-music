# -*- coding: utf-8 -*-
"""AMMusic Secrets PATHS_BLOB 工具：解密现有路径表 / 重加密整表（AES-256-ECB/PKCS7）。
用法:
  python secrets_tool.py dump                 # 打印当前路径表
  python secrets_tool.py add p31=qs/api/feed  # 追加(或覆盖)一条并重加密，输出新 BLOB
"""
import base64, hashlib, json, sys
from Crypto.Cipher import AES
from Crypto.Util.Padding import pad, unpad

SEED_PARTS = ["b8e4", "3c7a", "d1f9", "56ab", "0e2d", "9f4c", "7a15", "e30b"]
SEED_ORDER = [5, 2, 7, 0, 4, 1, 6, 3]
SEED = None
BLOB = ("jXEWuj68f0AvSt4Gm1dDer9fBC3i9F/+PF1etyfk6GGonwYQK6afgfkTPhzKnlC7cOKvVfiWfv3MS17CEqMbQWJpD7lyBmGnJfY0ERMLwnoW96nWJba4iw3V5kFsHWqic1o4FRwQt0MqOBdKOrE4WL3LKP7S2PwfHwVyUY2TikJxD4vg6+QDt35KidYFzj3MqqPBcZ5lBTcqe5I2fFmT8DJBseaUmxyQDmSVAd+7rYEfFyiziI7haRQEFY0Wy3VCG+ObVU3GQgnEPoUHVgw1Aa71vx1QTz5heuHDseVt75PLy1KY/LOl/ctS1DTgCfPotWS8PX0KGNhxKYrBkYxRqAc6DWrnTm0m5kdMjRBVzOC3AdfN/Ij6th9t3/xn859K357m/fqhYx6+8de7W98iW8gTMsyeH1jnNAioGdZYuNzp/McOoHNPJvr12r/ARywvr8KpanR00ZJk8TVU2iheZlm1aFiY34skadmKEMJ2KspOaLVYMsv83pDT6vTTlqEt8aPhU7TjhKsFyfrLlL/yOF0tWIkc/1zw/q+mw3HGJYOZOXo5p/fIHnGLcL1PQl+Lv++hX4H6wVR4MFlal3orhCtAWp8KjZOFwbHZsBINQrceJTDzJliJmov58PRqgA83nY9RYZsJ3gHrE8iYm6TxZW5f8RlF1ChU0yS+wH3oO6Lrmxkk6pHxpq76P+cln3PnD8xPOYyGW6844HYZdgqkGOnSD5RZsCDJWXbB03Gf5ma5SxNqdlYi376GsVNZgPL3CFrOQ73sme2STy1qCOLdTPXuI9A64vmjuknI2bXbAsoPia9lAnxTbGG9I+QpojKX4Ss3xxJgawM=")

def seed():
    global SEED
    if SEED is None:
        joined = "".join(SEED_PARTS[i] for i in SEED_ORDER) + "|am|core"
        SEED = hashlib.sha256(joined.encode()).digest()
    return SEED

def open_blob(blob):
    raw = base64.b64decode(blob)
    salt, body = raw[:8], raw[8:]
    key = hashlib.sha256(seed() + salt).digest()
    return unpad(AES.new(key, AES.MODE_ECB).decrypt(body), 16).decode("utf-8")

def seal(text):
    salt = __import__("os").urandom(8)
    key = hashlib.sha256(seed() + salt).digest()
    return base64.b64encode(salt + AES.new(key, AES.MODE_ECB).encrypt(pad(text.encode("utf-8"), 16))).decode()

def parse(text):
    m = {}
    for line in text.splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            m[k.strip()] = v.strip()
    return m

if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "dump"
    table = parse(open_blob(BLOB))
    if cmd == "dump":
        print(json.dumps(table, ensure_ascii=False, indent=1))
    elif cmd == "add":
        for item in sys.argv[2:]:
            k, v = item.split("=", 1)
            table[k.strip()] = v.strip()
        lines = [f"{k}={v}" for k, v in sorted(table.items())]
        print(seal("\n".join(lines) + "\n"))
    else:
        raise SystemExit("unknown cmd")
