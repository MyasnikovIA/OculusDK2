# SampleLibOVR

Минимальный пример использования Oculus DK2 из Java **напрямую через LibOVR 0.8** — без C++-прослойки, без Oculus SDK для C++, только JNA + LWJGL. Показывает, как из чистого Java:

- загрузить `LibOVRRT64_0_8.dll` и вызвать `ovr_Initialize` / `ovr_Create`;
- получить дескриптор HMD и FOV-порты глаз;
- создать swap-текстуры и mirror-текстуру через `ovr_CreateSwapTextureSetGL` / `ovr_CreateMirrorTextureGL`;
- опрашивать трекинг (`ovr_GetTrackingState`, `ovr_CalcEyePoses`) и строить off-axis проекции;
- рендерить сцену в две текстуры (левый/правый глаз) и отправлять кадр через `ovr_SubmitFrame`;
- вывести mirror-текстуру в обычное GLFW-окно для отладки.

---

## Требования

| Что | Версия |
|-----|--------|
| JDK | 11+ |
| Maven | 3.6+ |
| Oculus Runtime | **0.8** (установлен, `OVRService` запущен) |
| HMD | Oculus DK2 (подключён, виден системе) |
| ОС | Windows (используется `LibOVRRT64_0_8.dll` и `natives-windows`) |

Библиотека ищется в таком порядке:
1. `C:\Windows\System32\LibOVRRT64_0_8.dll` (для 32-битной JVM — `SysWOW64\LibOVRRT32_0_8.dll`)
2. `LibOVRRT64_0_8` (по `PATH`)
3. `LibOVR`

Если ни один вариант не загрузился — `OvrApi.loadOvr()` бросает `UnsatisfiedLinkError`.

---

## Сборка и запуск

```bash
mvn package
java -cp target/java-oculus-dk2-1.0-SNAPSHOT.jar com.oculus.dk2.Main
```

Окно GLFW 1280×720 откроется для отладки (туда блитится mirror-текстура Oculus Runtime). Шлем рендерит сцену сам.

---

## Управление

| Клавиша | Действие |
|---------|----------|
| `W` / `↑` | вперёд (по направлению взгляда, с учётом yaw мыши и VR-головы) |
| `S` / `↓` | назад |
| `A` / `D` | стрейф влево / вправо |
| `Q` / `E` | поворот «тела» (yaw) влево / вправо |
| `F` | сбросить мышиное смещение ориентации (`camYaw`, `camPitch` = 0) |
| `Esc` | выход |
| Мышь | FPV-обзор: yaw — вокруг мирового Y, pitch — локально после VR-головы |

Позиция камеры фиксирована по высоте (`EYE_HEIGHT = 1.6 м`), по X/Z — свободное перемещение.

---

## Архитектура

```
Main (GLFW + рендер-цикл)
 ├─ OvrManager         — жизненный цикл HMD, текстуры, трекинг, submitFrame
 │   ├─ OvrApi         — JNA-интерфейс к LibOVRRT64_0_8.dll
 │   ├─ OvrTypes       — JNA-структуры (ovrHmdDesc, ovrPosef, ovrFovPort, ...)
 │   └─ GlUtils        — off-axis проекция, lookAtRH, кватернионы
 ├─ Scene             — простая 3D-сцена (кубы-ориентиры, пол, сетка)
 └─ DesktopMirror     — захват рабочего стола через Robot → GL-текстура
```

### `OvrApi.java`

JNA-интерфейс `Library`. Объявлены только те функции, которые реально используются:

- `ovr_Initialize`, `ovr_Create`, `ovr_Destroy`, `ovr_Shutdown`
- `ovr_GetHmdDesc`, `ovr_ConfigureTracking`
- `ovr_CreateSwapTextureSetGL`, `ovr_CreateMirrorTextureGL`, `ovr_DestroySwapTextureSet`, `ovr_DestroyMirrorTexture`
- `ovr_SubmitFrame`, `ovr_GetTimeInSeconds`, `ovr_GetPredictedDisplayTime`
- `ovr_GetTrackingState`, `ovr_CalcEyePoses`, `ovr_GetRenderDesc`, `ovr_GetFovTextureSize`

Загрузка DLL — в статическом инициализаторе, с выбором 32/64-битной версии по `os.arch` и `OPTION_CALLING_CONVENTION = C_CONVENTION`.

### `OvrTypes.java`

JNA-структуры, повторяющие ABI LibOVR 0.8. Восстановлены вручную по заголовкам Oculus SDK. Используются как для чтения (дескриптор HMD, трекинг), так и для передачи указателей в `ovr_SubmitFrame` (структура `ovrLayerEyeFov` собирается вручную в `OvrManager.layerMem`).

### `OvrManager.java`

- `init()` — `ovr_Initialize`, `ovr_Create`, `ovr_ConfigureTracking`, чтение `ovrHmdDesc`, дефолтные FOV-порты (`1.3293, 1.3293, 1.0584, 1.0584` — типичные для DK2).
- `createTextures()` — создаёт swap-текстурсеты для левого/правого глаза и mirror-текстуру. Поскольку Oculus Runtime возвращает **не** GL-имена, а COM-подобные указатели, GL-идентификаторы «открываются» сканированием `glIsTexture` до и после создания — так `swapTexIdsLeft` / `swapTexIdsRight` / `mirrorTexId` узнают настоящие GL-имена, к которым потом привязываются FBO.
- `updateTracking(frameIndex)` — `ovr_GetPredictedDisplayTime` → `ovr_GetTrackingState` → `ovr_CalcEyePoses` с оффсетами ±`ipdHalf`. Результат — `eyePoses[0]` и `eyePoses[1]`.
- `beginEyeRender(eye)` — байндит FBO к текущей swap-текстуре глаза, выставляет viewport, чистит цвет/глубину.
- `getEyeViewMatrix(eye, camYaw, camPitch, camPos)` — композиция: `yawQ(camYaw) * eyeQ(IMU) * pitchQ(camPitch)`, позиционный трекинг головы вращается только на `yawQ`, чтобы не «уезжать» при наклоне.
- `submitFrame(frameIndex)` — вручную собирает `ovrLayerEyeFov` в `Memory` (152 байта), включая viewport, FOV и позы обоих глаз, и вызывает `ovr_SubmitFrame`.

### `GlUtils.java`

- `getProjectionMatrix(ovrFovPort)` — off-axis проекция с асимметричными `LeftTan/RightTan/UpTan/DownTan` (как в Oculus SDK).
- `lookAtRH`, `normalize`, `cross`, `dot` — базовая векторная математика.
- `quatFromAxisAngle`, `quatMultiply`, `quatRotate` — кватернионы для композиции «мышь + голова + pitch».

### `Scene.java`

Простая сцена на OpenGL 3.3 (шейдеры `#version 330`):

- **Куб** (36 индексов) — 9 кубов-ориентиров разного цвета вокруг старта (позиции от (5,0.5,-5) до (0,0.5,-30)).
- **Пол** — квадрат 400×400, тёмно-зелёный.
- **Сетка** — линии каждые 5 м, 400×400 м, для визуальной оценки перемещения.

Единый шейдер: `vp * model * vec4(position, 1)` → `gl_Position`, фрагмент — плоский `color`. Никаких нормалей и освещения.

### `DesktopMirror.java`

Захват рабочего стола через `java.awt.Robot.createScreenCapture` и загрузка в GL-текстуру (1280×720, `GL_BGRA`). В текущем `Main` **не используется** (оставлен как заготовка для будущего mirror-режима «показать рабочий стол в шлеме»). `update()` — захват + `glTexSubImage2D`, `cleanup()` — освобождение памяти и текстуры.

### `Main.java`

Рендер-цикл:

1. `GLFW.glfwPollEvents()` — обработка событий окна.
2. `vr.updateTracking(frame)` — **до** ввода, чтобы WASD читал свежий кватернион головы.
3. `handleMouse()` — применяет накопленные `pendingDX/DY` к `camYaw/camPitch`, `pitch` ограничен ±88°.
4. `handleKeyboard(window, dt, vr)` — WASD/стрелки, Q/E; направление движения = горизонтальная проекция `yawQ * headQ`.
5. Для каждого глаза: `beginEyeRender` → `getEyeViewMatrix` → `multiplyMatrices(proj, view)` → `scene.render(vp)`.
6. `vr.submitFrame(frame)` — отправка кадра в Oculus Runtime. Коды `-6000` (`DisplayLost`) и `-3000` (`HmdNotPresent`) — аварийный выход.
7. Блит mirror-текстуры (или левого глаза, если mirror не создался) в окно GLFW через `glBlitFramebuffer`.

---

## Ключевые моменты реализации

### Off-axis проекция

Oculus DK2 имеет асимметричный FOV (линзы смещены). Поэтому проекционная матрица строится не из симметричного `fovY`, а из четырёх тангенсов:

```java
m[0] = 2 / (RightTan + LeftTan);
m[5] = 2 / (UpTan + DownTan);
m[8] = (RightTan - LeftTan) / (RightTan + LeftTan);
m[9] = (UpTan - DownTan) / (UpTan + DownTan);
```

`m[8]` и `m[9]` — это сдвиг оптического центра (cx, cy). Без них изображение в шлеме «съезжает» и глаза видят разное.

### Обнаружение GL-текстур Oculus Runtime

`ovr_CreateSwapTextureSetGL` возвращает указатель на структуру `ovrSwapTextureSet`, внутри которой лежат `ovrTexture` с `PlatformData`, но **не** GL-имена. Runtime создаёт GL-текстуры сам, и их имена надо как-то узнать. Решение в `OvrManager`:

1. До вызова — массив `glIsTexture(1..128)`.
2. После вызова — снова.
3. Разница = новые GL-имена, это и есть текстуры swap-сета.

Работает, пока runtime не переиспользует существующие имена (на практике — не переиспользует).

### Композиция ориентаций

```
finalQuat = yawQ(camYaw) * eyeQ(IMU) * pitchQ(camPitch)
```

- `yawQ` — «тело» (мышь + Q/E), вращает вокруг мирового Y.
- `eyeQ` — абсолютная ориентация головы из IMU (quaternion из `ovrTrackingState.HeadPose`).
- `pitchQ` — локальный pitch мыши **после** VR-головы, чтобы мышь наклоняла взгляд относительно текущего VR-взгляда, а не мирового X.

Позиционный трекинг головы (`pose.Position`) вращается только на `yawQ` — иначе при наклоне головы камера «уплывала» бы по X/Z.

### Mirror-текстура

`ovr_CreateMirrorTextureGL` создаёт текстуру, в которую Oculus Runtime блитит итоговое (уже с линзовой дисторсией) изображение. В `Main` она читается через FBO и блитится в окно GLFW — это удобно для отладки: видно, что реально видят глаза, без надевания шлема.

Если mirror не создался (`mirrorTexId == 0`), `Main` фолбэчит на блит левого глаза — картинка без дисторсии, но хотя бы что-то.

### Почему `frameIndex` в `ovr_SubmitFrame` передаётся, а в `ovr_GetPredictedDisplayTime` — 0

`ovr_SubmitFrame` принимает `frameIndex` для внутренней статистики runtime (пропущенные кадры и т.п.). `ovr_GetPredictedDisplayTime(hmd, 0)` с нулём — стандартный приём: prediction time берётся «на следующий кадр» без привязки к конкретному индексу.

---

## Ограничения и известные проблемы

- **Только Oculus Runtime 0.8.** Более новые версии (1.x+) имеют другой ABI — структуры и сигнатуры не совпадут.
- **Только Windows.** Пути к DLL и `natives-windows` захардкожены.
- **FOV захардкожены** (`1.3293, 1.3293, 1.0584, 1.0584`). В `OvrManager.init()` есть код, который мог бы взять `DefaultEyeFov` из `hmdDesc`, но он не используется — при смене HMD (не DK2) FOV надо править вручную.
- **IPD захардкожен** (`ipdHalf = 0.032f` → IPD 64 мм). Для реального пользователя стоит брать из профиля Oculus.
- **Нет линзовой дисторсии в рендере** — её применяет Oculus Runtime при `ovr_SubmitFrame` (barrel distortion + chromatic aberration). Если runtime вдруг не применит (например, при `ovrLayerFlag_TextureOriginAtBottomLeft` без `ovrLayerFlag_NoDistortion`), картинка будет без дисторсии — это нормально для отладки через mirror.
- **`DesktopMirror` не подключён** к `Main` — класс есть, но вызовов `update()` в цикле нет.
- **Нет обработки потери HMD** кроме двух кодов возврата `ovr_SubmitFrame` (`-6000`, `-3000`).

---

## Связанные проекты

- `ChromeVR` — тот же LibOVR, но с рендером в браузере (Babylon.js) через WebSocket и захватом экрана (DXGI/BitBlt).
- `VrDisplayMPU9250` — самодельный шлем на ESP8266 + MPU6050, без Oculus Runtime вообще.
- `driver` — драйверы и вспомогательные файлы для DK2.