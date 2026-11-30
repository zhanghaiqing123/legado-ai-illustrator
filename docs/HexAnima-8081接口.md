# HexAnima 8081 本地接口 · 使用说明

> 适用于 v1.9.5-v73-localapi-v42（`/status` 返回 `1.9.5-v73+api42`）。
> 这是**给外部程序调用**的说明：酒馆（SillyTavern）插件、Python 脚本、网页、自动化工具等。

---

## 1. 它是什么

App 启动后会在本机回环地址上开一个 HTTP 服务：

```
http://127.0.0.1:8081
```

- 只绑定 `127.0.0.1`，**局域网/外网访问不到**，不用配防火墙；
- 协议与 LocalDream 兼容，酒馆现有的生图脚本把地址指过来就能用；
- 生图用的是 App **当前选中的模型和当前设置**，请求里没给的参数会继承 App 的值。

## 2. 前提条件

1. App 已经打开过（服务在 `Main.onCreate` 里启动）；
2. 至少下载好一个模型，并在主界面选中它；
3. 8081 没有被别的程序占用（最常见的是 Local Dream，它会抢同一个端口）；
4. 如果想在切到后台后还能调用：设置 → 后台保活 → **接口常驻**（默认开），或开 **保活悬浮窗**。

自检：浏览器打开 `http://127.0.0.1:8081/test`，能看到一个带进度条和画布的自测页就说明服务正常。

## 3. 五分钟上手

查状态：

```bash
curl -s http://127.0.0.1:8081/status
```

生成一张（最小请求，只给提示词）：

```bash
curl -N -s -X POST http://127.0.0.1:8081/generate \
  -H 'Content-Type: application/json' \
  -d '{"prompt":"1girl, solo, cherry blossoms"}'
```

`-N` 关掉 curl 的缓冲，才能边生成边看到 `data:` 行。

## 4. 端点总表

| 方法 | 路径 | 说明 |
|---|---|---|
| GET / HEAD | `/`、`/health`、`/status` | 同一个状态 JSON，用来判断服务是否在线 |
| GET | `/props` | App 当前生效的参数（步数、CFG、采样器、负向词、分辨率） |
| GET | `/log` | 服务端内存日志，最近 400 行纯文本 |
| GET | `/diag` | 诊断信息：版本、目录、已装模型、脚本状态 |
| GET | `/preview.png` | 当前这一步的预览图（生成过程中才有） |
| GET | `/last.png` | 上一张成品原图 |
| GET | `/test`、`/test.html` | 内置自测页（浏览器打开） |
| GET | `/card` | 模型页「MODEL BACKUP」卡片自检（调试用） |
| POST | `/generate` | 生图，SSE 流式返回 |
| OPTIONS | 任意 | 204 + CORS 头 |

### `/status` 返回

```json
{
  "status": "ok",
  "app": "HexAnima",
  "version": "1.9.5-v73+api42",
  "port": 8081,
  "activity": true,
  "screen": "Main",
  "model": "radiance-turbo-v2",
  "busy": false,
  "model_loaded": true,
  "generating": false,
  "last_error": ""
}
```

- `busy`：App 正在生成（包括从界面点的生成）；
- `model_loaded`：模型是否已加载到 NPU；
- `generating`：是否有接口任务在跑。

### `/props` 返回

```json
{
  "model_id": "radiance-turbo-v2",
  "steps": 8,
  "cfg": "1.5",
  "sampler": "euler",
  "scheduler": "sgm_uniform",
  "negative": "worst quality",
  "width": 512,
  "height": 768
}
```

## 5. `POST /generate` 详解

### 5.1 请求体

| 字段 | 类型 | 说明 |
|---|---|---|
| `prompt` | string | **必填**，提示词 |
| `negative_prompt` | string / null | 负向词。不传 = 用 App 的；`null` = **明确要空** |
| `steps` | int | 1–60，超出会被夹住。不传/0 = 用 App 的 |
| `cfg` | number/string | 浮点。不传/非法 = 用 App 的 |
| `width` + `height` | int | 同时给才生效，256–2048 |
| `size` | int | 正方形边长，256–2048 |
| `aspect_ratio` | string | 如 `"2:3"`、`"16:9"`，配合 `size` 当基准（默认 768） |
| `seed` | long | 不传 = 随机；传了用传的 |
| `sampler` / `scheduler` | string | 见 5.3；两者都给时以 `scheduler` 为准（它同时决定采样器） |

尺寸三种写法优先级：`width`+`height` > `aspect_ratio`(+`size`) > `size` > 用 App 当前分辨率。

### 5.2 尺寸修正

接口会把不合法尺寸**自动修正**到最近可用值，而不是报错：

1. 宽高都夹到 **256–2048**；
2. 对齐到 **16 的倍数**；
3. patch 数 `(w/16)×(h/16)` 必须是 **32 的倍数**——不满足时**增高** `h`，最多加到 2048。

所以请求 1000×700 可能实际得到 1008×704 之类；`width`/`height` 以响应里的为准。

### 5.3 采样器 / 调度器

`sampler`、`scheduler` 两个字段都认，大小写不敏感，支持这些名字：

```
lcm · dpm++2m · dpm++2m_sde · dpm2 · euler · euler_a
ddim · lms · heun · res_multistep · ipndm · tcd · er_sde
```

调度器后缀（A1111 风格）：

```
_karras · _exponential · _normal / _discrete
```

例：`"scheduler": "euler_a_karras"` 会被拆成采样器 `euler_a` + 调度器 `karras`。

> 注意：本 App 里「Normal」的内部名字就是 `discrete`，所以 `_normal` 映射到 `discrete` 是正确行为。

### 5.4 参数继承规则

**请求里给了 → 用请求的；没给 / 空 / 0 → 用 App 当前生效的值。**

| 字段 | 传了 | 没传 / `""` / 0 | `null` |
|---|---|---|---|
| `prompt` | 用 | 报错（必填） | 报错 |
| `negative_prompt` | 用 | 用 App 的 | **明确要空负向词** |
| `steps` | 用（夹 1–60） | 用 App 的 | 同左 |
| `cfg` | 用 | 用 App 的 | 同左 |
| `sampler` / `scheduler` | 用 | 用 App 的（成对） | 同左 |
| 尺寸 | 用 | 用 App 当前分辨率 | 同左 |
| `seed` | 用 | 随机 | 随机 |

「用 App 的」取的是**出图时真正生效的那份设置**（不是出厂默认）。所以你在 App 里改完，下一次极简请求立刻跟着变。

**只会回写请求里真给了的字段**：极简脚本调用一百次，也不会改掉 App 里存的配置。

最小请求：

```json
{"prompt": "1girl, solo"}
```

日志里会标出这次哪些字段是继承的：`inherit=[negative,steps,cfg,sampler,size]`。

### 5.5 种子（seed）

- 不传 / `null` → 服务端随机生成一个，返回里如实回报；
- 传了 → 用你给的值；
- **不会改动 App 界面上的 seed 设置**：界面里的 `-1`（随机）还是 `-1`，你手填的数字也保持不变。接口的种子只对这一次生成有效。

## 6. 响应（SSE）

`Content-Type: text/event-stream`，每行一个 `data: <json>`，事件之间空行分隔。

### progress

```json
{"type":"progress","step":4,"total_steps":8,"percent":50}
```

### complete

```json
{"type":"complete","image":"<base64>","width":512,"height":768,"seed":123456,"generation_time_ms":13671}
```

**`image` 是裸 RGB 数据**（每像素 3 字节，逐行排列，无行填充、无 alpha），不是 PNG/JPEG。512×768 对应 base64 长度约 `1,179,648` 字符。

### error

```json
{"type":"error","message":"..."}
```

## 7. 示例代码

### 7.1 存成 PNG（Python，纯标准库）

```python
import base64, json, struct, zlib, urllib.request

def save_png(path, rgb, w, h):
    raw = b''.join(b'\x00' + rgb[y*w*3:(y+1)*w*3] for y in range(h))
    def chunk(t, d):
        c = t + d
        return struct.pack('>I', len(d)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)
    png = (b'\x89PNG\r\n\x1a\n'
           + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0))
           + chunk(b'IDAT', zlib.compress(raw))
           + chunk(b'IEND', b''))
    open(path, 'wb').write(png)

req = urllib.request.Request(
    'http://127.0.0.1:8081/generate',
    data=json.dumps({"prompt": "1girl, solo, cherry blossoms"}).encode(),
    headers={'Content-Type': 'application/json'})
with urllib.request.urlopen(req, timeout=1800) as r:
    for line in r:
        line = line.decode('utf-8').strip()
        if not line.startswith('data: '):
            continue
        ev = json.loads(line[6:])
        if ev['type'] == 'progress':
            print(f"\r{ev['percent']:3d}%", end='', flush=True)
        elif ev['type'] == 'complete':
            rgb = base64.b64decode(ev['image'])
            save_png('out.png', rgb, ev['width'], ev['height'])
            print(f"\ndone: {ev['width']}x{ev['height']} seed={ev['seed']}")
        elif ev['type'] == 'error':
            print('\nerror:', ev['message'])
```

### 7.2 浏览器（JS，canvas 还原）

```js
const r = await fetch('http://127.0.0.1:8081/generate', {
  method: 'POST',
  headers: {'Content-Type': 'application/json'},
  body: JSON.stringify({prompt: '1girl, solo'})
});
const rd = r.body.getReader(), dec = new TextDecoder();
let buf = '';
for (;;) {
  const {done, value} = await rd.read();
  if (done) break;
  buf += dec.decode(value, {stream: true});
  const lines = buf.split('\n'); buf = lines.pop();
  for (const line of lines) {
    if (!line.startsWith('data: ')) continue;
    const ev = JSON.parse(line.slice(6));
    if (ev.type === 'complete') {
      const bin = atob(ev.image), arr = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
      const cv = document.createElement('canvas');
      cv.width = ev.width; cv.height = ev.height;
      const cx = cv.getContext('2d');
      const img = cx.createImageData(ev.width, ev.height);
      for (let k = 0; k < ev.width * ev.height; k++) {
        img.data[k*4]   = arr[k*3];
        img.data[k*4+1] = arr[k*3+1];
        img.data[k*4+2] = arr[k*3+2];
        img.data[k*4+3] = 255;
      }
      cx.putImageData(img, 0, 0);
      document.body.appendChild(cv);
    }
  }
}
```

> 浏览器的页面如果不在 `127.0.0.1` 上，会受同源策略限制；自测页 `/test` 就是为此内置的。

## 8. 并发

**同一时间只跑一个任务。** 服务端用一把锁串行化生成，实际顺序是：

1. 第二个请求会**先收到 `200` 响应头和一条 `progress(percent:0)`**（这是设计上先发头）；
2. 然后**阻塞在锁上**，等第一个任务结束——这段时间**没有任何 `data:`**，客户端看起来就是"连上了但没动静"；
3. 轮到它时，如果 App 仍然在生成（比如界面又点了一次），会收到 `{"type":"error","message":"HexAnima is busy (already generating)"}`。

所以：

- 调用方最好**串行调用**，不要并发狂发；
- 客户端超时要设够长（建议 ≥ 30 分钟），否则会在排队期间误判超时；
- 想先判断再发，用 `/status` 的 `busy` / `generating`；
- App 界面上点生成，同样占用这个锁。

## 9. 排错

| 现象 | 原因 / 处理 |
|---|---|
| `connection refused` | App 没运行，或还没启动服务（重新打开 App，等 1 秒） |
| 浏览器打不开 `/test` | 同上；注意必须是 `127.0.0.1`，不是局域网 IP |
| `bind failed`（日志里） | 8081 被占：多半是 Local Dream，退出它 |
| `404 {"error":"not found"}` | 路径写错；注意是 `POST /generate`、`GET /status` |
| SSE 立刻返回 `error: empty prompt` | `prompt` 为空 |
| 一直没数据 | 排队中（见第 8 节），或模型正在加载（首次可能要几十秒） |
| `the phone got too hot` | 撞温控，等手机凉下来，或降步数/分辨率 |
| 生成失败，提示看日志 | `GET /log`，或 App 私有目录 `files/anima/animad.log` |
| 尺寸和你要求的不一样 | 被自动修正了（见 5.2），以响应里的宽高为准 |

## 10. 安全

- 只监听 `127.0.0.1`，本机任意 App 都能调用（没有鉴权）——这是本地工具的常态；如果担心，别在不可信的 App 环境里开着服务；
- 生成的图片保存在 App 的历史/相册里，接口本身不落盘别的文件；
- 接口不会改你的模型、不会改你的设置（只回写请求里给了的字段，且只在本次生效）。

## 11. 与 LocalDream 的差异

| | LocalDream | 本接口 |
|---|---|---|
| 端口 | 8081 | 8081 |
| `POST /generate` | SSE | SSE，字段兼容 |
| `image` | 裸 RGB base64 | 同 |
| 并发 | 单任务 | 单任务（排队，见第 8 节） |
| 额外端点 | — | `/props`、`/log`、`/diag`、`/card`、`/preview.png`、`/test` |
| 参数继承 | 部分 | 完整（没给的用 App 当前设置） |
| 种子 | 写回界面 | 只对本次生效，不改界面 |

## 12. 保活（ColorOS 等系统）

系统可能把后台的 App 冻结（进程被 `SIGSTOP`），表现为：8081 探测变灰、生成进度停住、切回窗口又继续。

设置里有两个开关：

- **接口常驻**（默认开）：挂一个前台服务 + 常驻通知，进程不进 cached 桶；
- **保活悬浮窗**（默认关）：1×1 透明窗口，让进程保持「有可见窗口」，实测在 ColorOS 17 上能避免最小化后被冻结。

两者都只是提高存活概率，不能绕过系统级冻结。

---

## 附：一条命令自检

```bash
curl -s http://127.0.0.1:8081/status | head -c 200; echo; \
curl -N -s -X POST http://127.0.0.1:8081/generate \
  -H 'Content-Type: application/json' -d '{"prompt":"1girl"}' | head -3
```
