# ChromeVR

Мост **Oculus DK2 ↔ Chromium**: сцена рендерится в браузере (Babylon.js), а Java-сторона обеспечивает трекинг головы по WebSocket и (в режиме Compositor) доставку картинки в шлем через Oculus Runtime с линзовой дисторсией.

Идея: не писать собственный рендерер под DK2, а переиспользовать браузер как «движок сцены» и оставить Java только транспорт (трекинг) и композитинг (дисторсия + submit).

---

## Два режима работы

Выбираются в `Main` (см. `OperationMode`):

### `COMPOSITOR` (по умолчанию)

```
┌─────────────┐   DXGI/BitBlt   ┌──────────────┐   glBlitFramebuffer   ┌──────────┐   ovr_SubmitFrame   ┌────────┐
│  Chromium   │ ──────────────► │ screenTex    │ ────────────────────► │ swapTex  │ ──────────────────► │  DK2   │
│ (index.html)│                 │ (левая/правая│                       │ L / R    │  (дисторсия в       │        │
└─────────────┘                 │  половины)   │                       └──────────┘   Oculus Runtime)   └────────┘
       ▲                        └──────────────┘
       │  WebSocket: pose JSON
       │
┌──────┴──────────────┐
│  TrackingBroadcaster │  ← ovr_GetTrackingState (200 Гц)
└──────────────────────┘
```

- Java захватывает **весь рабочий стол** (включая окно браузера) через DXGI Desktop Duplication или GDI BitBlt.
- Левая половина экрана → swap-текстура левого глаза, правая → правого (GPU-блит, см. `OvrManager.blitScreenToEyes`).
- `ovr_SubmitFrame` применяет линзовую дисторсию и хроматическую аберрацию.
- Браузер может быть где угодно, окно может быть любым — важно только, чтобы в нём был открыт `www/index.html` в F11.
- Трекинг головы идёт в браузер по WebSocket, сцена вращается, Java просто зеркалит её в шлем.

### `EXTENDED`

```
┌──────────────────────── DK2 как второй монитор 1920×1080 ──────────────────────────┐
│  ┌───────────────────────┐  ┌───────────────────────┐                              │
│  │  левая половина       │  │  правая половина      │                              │
│  │  Chromium (F11)       │  │  Chromium (F11)       │                              │
│  │  camL (Babylon)       │  │  camR (Babylon)       │                              │
│  └───────────────────────┘  └───────────────────────┘                              │
└────────────────────────────────────────────────────────────────────────────────────┘
                    ▲
                    │  WebSocket: pose JSON
                    │
           ┌────────┴───────────┐
           │ TrackingBroadcaster│
           └────────────────────┘
```

- DK2 выставлен в Windows как обычный монитор (Oculus Config Utility → Tools → Advanced → **Extended Mode**).
- Никакого `ovr_SubmitFrame` и линзовой дисторсии — браузер сам рисует стерео-пару (две камеры с IPD в одном canvas, `viewport` 0..0.5 и 0.5..1).
- Java только шлёт трекинг через WebSocket.
- Компьютер пользователя видит DK2 как второй экран; окно браузера перетаскивается туда, F11.

---

## Требования

| Что | Версия |
|-----|--------|
| JDK | 21 |
| Maven | 3.6+ |
| Oculus Runtime | **0.8** (для `LibOVRRT64_0_8.dll`), `OVRService` запущен |
| HMD | Oculus DK2 |
| ОС | Windows (DXGI, GDI, `LibOVRRT64_0_8.dll`) |
| Браузер | Chrome / Edge / Chromium (F11 для fullscreen) |
| Babylon.js | подключается с CDN в `www/index.html` |

Для **Compositor** режима нужен ещё и рабочий OpenGL 3.3 (LWJGL/GLFW создаёт скрытое окно для GL-контекста).

---

## Сборка и запуск

```bash
mvn package
```

### Compositor (по умолчанию)

```bash
java -cp target/java-oculus-dk2-1.0-SNAPSHOT.jar com.oculus.dk2.chrome.Main
```

или явно:

```bash
java -cp ... com.oculus.dk2.chrome.Main --mode=compositor
```

Затем откройте `www/index.html` в Chrome/Edge, нажмите **F11**. Java захватит экран и отправит в DK2.

### Extended

1. Oculus Config Utility → Tools → Advanced → **Oculus Display Mode = Extended**.
2. В Windows Display Settings расположите DK2 как второй монитор.
3. Запустите:

```bash
java -cp ... com.oculus.dk2.chrome.Main --mode=extended
```

4. Перетащите окно Chrome на монитор DK2, нажмите **F11**.

### Полезные `-D` свойства

| Свойство | По умолчанию | Смысл |
|----------|-------------|-------|
| `-Ddk2.mode=extended\|compositor` | `DEFAULT_MODE` в `Main` | режим работы (если не передан `--mode=`) |
| `-Ddk2.ws.port=8765` | 8765 | порт WebSocket (если не передан `--ws-port=`) |
| `-Ddk2.capture=auto\|dxgi\|bitblt` | `auto` | бэкенд захвата экрана |
| `-Ddk2.preview=true` | `false` | показать окно GLFW с превью (Compositor) |
| `-Ddk2.mirror=true` | `false` | использовать mirror-текстуру Oculus для превью (Compositor) |
| `-Ddk2.window.width=960` | 960 | ширина окна превью |
| `-Ddk2.window.height=540` | 540 | высота окна превью |

---

## Управление в браузере

| Клавиша | Действие |
|---------|----------|
| `W` / `S` | вперёд / назад |
| `A` / `D` | стрейф влево / вправо |
| `←` / `→` (или `Q` / `E`) | поворот «тела» (yaw) |
| `↑` / `↓` | движение вперёд / назад (дублирует W/S) |
| `Shift` | бег (×2.5) |
| `R` | сброс позиции и yaw |

В браузере поза шлема (yaw/pitch/roll + позиция IMU) накладывается поверх `walkPos` / `walkYaw` — то есть можно и ходить с клавиатуры, и вертеть головой.

---

## Архитектура

```
Main (выбор режима)
 ├─ ExtendedModeRunner      — режим Extended
 │   ├─ OvrManager          — только init() и destroy(), без GL-текстур
 │   ├─ PoseWebSocketServer — WS на 127.0.0.1:8765
 │   └─ TrackingBroadcaster — 200 Гц опрос ovr_GetTrackingState → broadcast()
 │
 └─ runCompositorMode()     — режим Compositor
     ├─ GLFW (скрытое окно) — только для GL-контекста
     ├─ OvrManager          — init, createTextures, createScreenTexture,
     │                        uploadScreenTexture, blitScreenToEyes, submitFrame
     ├─ DxgiCapture         — захват экрана (DXGI Desktop Duplication)
     ├─ ScreenCapture       — fallback захвата (GDI BitBlt)
     ├─ PoseWebSocketServer — WS на 127.0.0.1:8765
     └─ TrackingBroadcaster — 200 Гц опрос ovr_GetTrackingState → broadcast()
```

Общие для обоих режимов:

- **`OvrApi.java`** — JNA-интерфейс к `LibOVRRT64_0_8.dll`.
- **`OvrTypes.java`** — JNA-структуры (`ovrHmdDesc`, `ovrFovPort`, `ovrPosef`, `ovrSwapTextureSet`).
- **`GlUtils.java`** — off-axis проекция, `lookAtRH`, кватернионная математика.
- **`PoseWebSocketServer.java`** — приём подключений браузера, рассылка JSON с позой.
- **`TrackingBroadcaster.java`** — отдельный поток: `ovr_GetPredictedDisplayTime` → `ovr_GetTrackingState` → `ws.broadcast(...)`.

---

## Формат WebSocket

Сервер (`PoseWebSocketServer`) шлёт браузеру JSON на каждое обновление трекинга (~200 Гц):

```json
{
  "t": 1234.567,
  "yaw":   0.123,
  "pitch": -0.045,
  "roll":  0.001,
  "x": 0.012, "y": 0.034, "z": -0.056,
  "qx": 0.0, "qy": 0.0, "qz": 0.0, "qw": 1.0,
  "ipd": 0.064,
  "fov": { "up": 1.3293, "down": 1.3293, "left": 1.0584, "right": 1.0584 }
}
```

- `yaw`/`pitch`/`roll` — извлечены из кватерниона головы (`quatToYawPitchRoll`, порядок YXZ, радианы).
- `x/y/z` — позиция головы из `ovrTrackingState.HeadPose.Position` (метры).
- `qx/qy/qz/qw` — исходный кватернион (на случай, если браузеру нужен полный поворот, а не YPR).
- `ipd` и `fov` — из `OvrManager` (захардкожены `0.064` и DK2-дефолты), браузер использует их для стерео-камер.

Новый клиент при `onOpen` сразу получает последний `lastJson` — чтобы не ждать первого сэмпла.

---

## Compositor: захват и блит

### DXGI Desktop Duplication (`DxgiCapture`)

Повторяет подход OBS Studio: свой capture-поток с `AcquireNextFrame(20ms) → CopyResource → ReleaseFrame → Map → memcpy` в `ByteBuffer`. COM-интерфейсы (`IDXGIFactory1`, `IDXGIOutput1`, `ID3D11Texture2D`, `IDXGIOutputDuplication`, `ID3D11DeviceContext`) вызываются через JNA по vtable-индексам (`Function.ALT_CONVENTION`).

- Формат — `DXGI_FORMAT_B8G8R8A8_UNORM`, **top-down** (строка 0 = верх экрана).
- Staging-текстура `D3D11_USAGE_STAGING` с `CPU_ACCESS_READ`, `Map(READ)` → копирование в `sharedBuf`.
- На `DXGI_ERROR_ACCESS_LOST` (например, смена разрешения) — пересоздание `IDXGIOutputDuplication`.
- Публичный API: `uploadIfNew(consumer)` — как у `ScreenCapture`; `isTopDown() = true`.
- `isAvailable()`, `getWidth()`, `getHeight()`, `getUploadsCount()`, `start()`, `stop()`, `cleanup()`.

### GDI BitBlt (`ScreenCapture`)

Fallback: `CreateDIBSection` с `biHeight > 0` (**bottom-up**, как ждёт Oculus), `BitBlt(SRCCOPY)` в фоновом потоке. `SetProcessDPIAware()` для корректных размеров на HiDPI. Тот же API: `uploadIfNew(consumer)`.

### GPU-блит в глаза (`OvrManager.blitScreenToEyes`)

```
screenTex (BGRA, W×H) ──┬─ левая половина (0..W/2)   → swapTexLeft  (texWidth×texHeight)
                        └─ правая половина (W/2..W)  → swapTexRight (texWidth×texHeight)
```

Через `glBlitFramebuffer` (read FBO = `screenFbo`, draw FBO = `eyeFbo[eye]`), с `GL_LINEAR`.

**Ориентация** зависит от бэкенда:

- `screenTopDown = false` (BitBlt, bottom-up): `dstY0 = 0, dstY1 = texHeight` — без флипа.
- `screenTopDown = true` (DXGI, top-down): `dstY0 = texHeight, dstY1 = 0` — Y-флип прямо в `glBlitFramebuffer` (отрицательные Y-координаты допустимы).

Это даёт нулевую стоимость флипа — всё на GPU, без копирования на CPU.

### Альтернатива: mirror-текстура

Если `-Ddk2.mirror=true`, превью (окно GLFW) блитится из `mirrorTexId` (Oculus Runtime сам туда пишет итоговое изображение с дисторсией). Иначе — из левого swap-текстуры (без дисторсии). На сам рендер в шлем это не влияет.

---

## Extended: трекинг-онли

`ExtendedModeRunner.run(wsPort)`:

1. `OvrManager.init()` — **без** `createTextures()` и **без** GL-контекста. Только `ovr_Initialize`, `ovr_Create`, `ovr_ConfigureTracking`, чтение `hmdDesc`.
2. `PoseWebSocketServer ws = new PoseWebSocketServer(wsPort, 0.064f, 1.3293f, 1.3293f, 1.0584f, 1.0584f)`.
3. `TrackingBroadcaster tracker = new TrackingBroadcaster(vr.hmd, ws, 5L)` — 200 Гц.
4. Главный поток ждёт `CountDownLatch` до Ctrl+C. В `finally` — `tracker.shutdown()`, `ws.shutdown()`, `vr.destroy()`.

Никакого `ovr_SubmitFrame`, никаких swap-текстур. DK2 в этом режиме — обычный монитор, Oculus Runtime используется только для доступа к IMU.

---

## TrackingBroadcaster

Отдельный поток (`Thread.NORM_PRIORITY + 2`) с циклом:

```java
double ftiming    = ovr_GetPredictedDisplayTime(hmd, 0);
double sampleTime = ovr_GetTimeInSeconds();
ovr_GetTrackingState(trackingMem, hmd, ftiming, (byte) 1);
// ovrTrackingState.HeadPose лежит с offset 0:
//   Orientation (x,y,z,w) → 0,4,8,12
//   Position    (x,y,z)   → 16,20,24
ws.broadcast(quat, pos, sampleTime, null);
```

- `timeBeginPeriod(1)` через `winmm` — точность `Thread.sleep` 1 мс на Windows.
- Период по умолчанию — **5 мс** (200 Гц), задаётся в конструкторе (`periodMs`).
- При отставании больше `5 * periodNs` — сбрасывает долг (`next = now`), чтобы не копить.
- Ошибки LibOVR/WS не роняют поток.

---

## Браузерная сцена (`www/index.html`)

Babylon.js-сцена:

- **Две камеры** (`camL`, `camR`) — `FreeCamera` с `parent = rig`, `viewport` 0..0.5 и 0.5..1, `fov = CAMERA_FOV_DEFAULT = 1.85` рад (~106°).
- **`rig`** (`TransformNode`) — позиция и ориентация шлема: `RotationYawPitchRoll(totalYaw, pitch, roll)` с учётом конверсии Oculus (RH) → Babylon (LH): `FLIP_YAW = -1`, `FLIP_PITCH = -1`, `FLIP_ROLL = +1`, `FLIP_X = +1`, `FLIP_Y = +1`, `FLIP_Z = -1`.
- **`walkPos` / `walkYaw`** — WASD-перемещение и Q/E-поворот, складываются с позой из WS.
- **Предсказание позы** — линейная экстраполяция по скорости (`vel.*`, ограничена `VEL_LIMIT_ANG = 20 рад/с`, `VEL_LIMIT_POS = 5 м/с`), глубина `MAX_EXTRAP = 0.12 с`.
- **Сцена**: чекер-пол 400×400, 12 цветных столбов по кругу, 6 кубов внутри, 4 арки (N/S/E/W), 4 платформы, 8 «гор» на периферии, вращающийся орб на вершине центральной башни.
- **HUD** — статус WS, счётчик сообщений, FPS, текущие yaw/pitch/roll, позиция трекинга, walkPos/walkYaw, IPD.

Камера в браузере — **не** off-axis: `camL.viewport` / `camR.viewport` делят canvas пополам, `fov` симметричен. Для Extended-режима этого достаточно (линзы DK2 дают собственную дисторсию, а браузер рисует «плоскую» стерео-пару). Для Compositor-режима картинка всё равно проходит через Oculus Runtime, который применяет дисторсию и кроп — так что симметричный FOV там тоже работает, но геометрия чуть менее точная, чем при настоящем off-axis.

---

## Ключевые моменты реализации

### Обнаружение GL-текстур Oculus Runtime

`ovr_CreateSwapTextureSetGL` не возвращает GL-имена — только COM-подобный указатель. `OvrManager` сканирует `glIsTexture(1..128)` до и после вызова; разница = новые GL-имена (`swapTexIdsLeft`, `swapTexIdsRight`, `mirrorTexId`). Это единственный способ добраться до текстур, в которые Runtime пишет mirror, и в которые мы блитим swap-текстуры.

### GPU-флип DXGI

Top-down буфер DXGI нельзя просто залить в swap-текстуру без флипа — изображение будет вверх ногами. Вместо CPU-флипа (дорого для 1920×1080) используется `glBlitFramebuffer` с перевёрнутыми Y-координатами:

```java
int dstY0 = screenTopDown ? texHeight : 0;
int dstY1 = screenTopDown ? 0         : texHeight;
glBlitFramebuffer(0, 0, halfW, screenH, 0, dstY0, texWidth, dstY1, ...);
```

### JNA-вызовы COM

DXGI/D3D11 — COM-интерфейсы. В JNA они вызываются вручную:

```java
Pointer vtable = obj.getPointer(0);
Pointer method = vtable.getPointer((long) idx * Native.POINTER_SIZE);
Function fn = Function.getFunction(method, Function.ALT_CONVENTION);
fn.invokeInt(obj, arg1, arg2, ...);
```

Индексы (`IDX_QI = 0`, `IDX_Release = 2`, `IDX_DuplicateOutput = 22`, `IDX_AcquireNextFrame = 4`, ...) взяты из заголовков DXGI/D3D11.

### Почему не `ovr_SubmitFrame` в Extended

В Extended-режиме DK2 — обычный монитор, Oculus Runtime не владеет дисплеем. Вызов `ovr_SubmitFrame` в этом режиме либо вернёт ошибку, либо ничего не сделает. Поэтому `ExtendedModeRunner` вообще не создаёт swap-текстуры и не вызывает submit — только трекинг.

### Почему `PoseWebSocketServer` в двух вариантах

В `com.oculus.dk2.display` (VrDisplayMPU9250) сервер пробрасывает сырой JSON от ESP как есть. В `com.oculus.dk2.chrome` (ChromeVR) сервер сам формирует JSON из `quat`/`pos`, добавляет `ipd`, `fov`, `t`. Это два разных класса с одинаковым именем в разных пакетах.

---

## Ограничения и известные проблемы

- **Только Windows** — DXGI, GDI, `LibOVRRT64_0_8.dll`, `winmm`.
- **Oculus Runtime 0.8** — старый ABI; с 1.x не совместим.
- **IPD и FOV захардкожены** (`0.064 м`, DK2-дефолты `1.3293/1.3293/1.0584/1.0584`). При смене HMD — править в `Main` / `ExtendedModeRunner` и в `OvrManager.init()`.
- **Compositor захватывает весь рабочий стол**, а не окно браузера. Если на экране есть другие окна — они попадут в шлем. Для чистого результата — F11 на браузере и никаких других окон.
- **DXGI Desktop Duplication** работает только на Windows 8+ и только для первичного адаптера/выхода. На системах с несколькими GPU (ноутбуки с Optimus) может не инициализироваться — тогда сработает fallback на BitBlt (`-Ddk2.capture=auto`).
- **BitBlt медленнее DXGI** и не видит защищённый контент (DRM-окна будут чёрными).
- **В Extended-режиме нет линзовой дисторсии** — её дают только линзы DK2 физически. Если изображение в шлеме выглядит «плоским» по краям — это ожидаемо; для дисторсии нужен Compositor-режим или шейдер баррель-дисторсии в браузере (не реализован).
- **`TrackingBroadcaster` использует `ovr_GetPredictedDisplayTime(hmd, 0)`** — prediction time для «следующего кадра», а не для конкретного `frameIndex`. Для 200 Гц это нормально, но при просадках FPS предсказание может быть неточным.
- **Нет обработки `DisplayLost` / `HmdNotPresent`** в `TrackingBroadcaster` — при отключении шлема `ovr_GetTrackingState` может вернуть мусор; `OvrManager` не проверяет `TrackingState.StatusFlags`.
- **Нет graceful shutdown по SIGINT в Compositor-режиме** — только `Esc` в окне превью (если оно показано) или закрытие окна. В Extended — Ctrl+C через shutdown hook.

---

## Связанные проекты

- `SampleLibOVR` — тот же LibOVR, но с собственным OpenGL-рендером (LWJGL) и `DesktopMirror` вместо браузера.
- `VrDisplayMPU9250` — самодельный шлем на ESP8266 + MPU6050, без Oculus Runtime; использует тот же WebSocket-протокол и `www/index.html`.
- `driver` — драйверы и вспомогательные файлы для DK2.