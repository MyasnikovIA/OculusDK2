OculusDK2 — исследование и ручная реализация VR

Репозиторий собирает несколько экспериментов, цель которых — разобраться, как работает Oculus DK2 «под капотом»: от прямого вызова Oculus Runtime через JNA до полностью самодельного шлема на ESP8266 + MPU9250 и браузерного рендера стерео-пары.

## 💡 Зачем это было реализовано

Репозиторий — это **исследование VR «под капотом» и ручная реализация того же самого без Oculus SDK целиком**. Задача была не сделать продукт, а **понять технологию**: как Oculus DK2 работает на самом деле, что в нём «от софта», а что — от железа.

Идея простая: **DK2 — это два экрана (по половине на глаз), IMU и линзы. Всё остальное — софт.** Здесь показано, как эту «остальную часть» можно написать самому, не используя Oculus SDK как чёрный ящик.

Принцип тот же, что и в других моих проектах: **чтобы понять технологию, её проще реализовать самостоятельно** и пройти часть пути самому — чтобы увидеть, как это мог бы сделать автор (своего рода **реверс-инжиниринг «чёрного ящика»**), а затем, по мотивам того, что понял и проверил руками, написать собственную версию.

Три проекта — это три шага по одной оси **«от готового runtime к полностью самодельному шлему»**:

- **`SampleLibOVR`** — минимальный пример: прямой вызов `LibOVRRT64_0_8.dll` из Java через JNA, без C++-прослойки. Показывает, что скрывается за «Oculus SDK»: инициализация, HMD-дескриптор, swap-текстуры, трекинг, off-axis проекции, `ovr_SubmitFrame`. Это отправная точка — «как это работает, если не прятать за SDK».
- **`ChromeVR`** — мост **DK2 ↔ Chromium**: сцена рендерится не в OpenGL-приложении, а в браузере (Babylon.js), а Java только транслирует позу головы по WebSocket и (в режиме Compositor) доставляет картинку в шлем через Oculus Runtime с линзовой дисторсией. Смысл — **переиспользовать браузер как движок сцены**, оставив Java только транспорт и композитинг.
- **`VrDisplayMPU9250`** — полностью самодельный шлем: 7" экран + MPU6050/MPU9250 + ESP8266. Никакого Oculus Runtime вообще — ESP читает IMU, Java-мост пробрасывает позу по WebSocket, браузер рендерит стерео-пару. Это финальная точка пути: **всё, что делает DK2, собрано с нуля** — от датчика до рендера.

Ключевые вопросы, на которые отвечает репозиторий:

- Как DK2 видит систему: `ovrHmdDesc`, FOV-порты, swap-текстуры, mirror-текстура? Как это вызвать из Java напрямую, без C++?
- Что такое **off-axis проекция** и почему без неё глаза видят разное?
- Как захватить экран (DXGI Desktop Duplication / GDI BitBlt) и отправить его в шлем с дисторсией?
- Как сделать **свой шлем**: IMU → COM-порт → WebSocket → браузер → стерео-рендер?
- Как компенсировать дрейф yaw без магнитометра? Как настраивать IPD/FOV/конвергенцию на глаз?

Это **учебный реверс-инжиниринг**: не «как использовать SDK», а «как это устроено и как повторить». Проект не претендует на продуктовость — он про понимание. Но именно из этого понимания вырастают и рабочие инструменты (мост DK2 ↔ браузер, самодельный шлем), и понимание, почему в VR всё работает так, а не иначе.


![exampleI_img.png](img/exampleI_img.png)
![IMG_20261217_020558.jpg](img/IMG_20261217_020558.jpg)
![img2.png](img/img2.png)

Идея простая: DK2 — это два экрана (по половине на глаз), IMU и линзы. Всё остальное — софт. Здесь показано, как эту «остальную часть» можно написать самому, не используя Oculus SDK целиком.
Состав репозитория
1. SampleLibOVR — минимальный пример на LibOVR (com.oculus.dk2)

Прямой вызов LibOVRRT64_0_8.dll из Java через JNA без C++-прослойки.

    OvrApi — JNA-интерфейс к Oculus Runtime 0.8 (загрузка DLL, объявление функций ovr_Initialize, ovr_Create, ovr_SubmitFrame, ovr_GetTrackingState и т.д.).

    OvrTypes — JNA-структуры (ovrHmdDesc, ovrFovPort, ovrPosef, ovrSwapTextureSet), повторяющие ABI LibOVR.

    OvrManager — жизненный цикл HMD: инициализация, создание swap-текстур и mirror-текстуры, загрузка позы, отправка кадра (ovr_SubmitFrame с ovrLayerType_EyeFov).

    GlUtils — проекционная матрица из ovrFovPort (off-axis), lookAtRH, кватернионная математика.

    Scene — простая 3D-сцена на LWJGL (OpenGL 3.3): кубы-ориентиры, пол, сетка.

    DesktopMirror — захват рабочего стола через java.awt.Robot и загрузка в GL-текстуру.

    Main — GLFW-окно + рендер-цикл: трекинг → две проекции (L/R) → ovr_SubmitFrame → blit mirror-текстуры в окно для отладки.

Сборка: Maven, mvn package, запуск Main. Требуется установленный Oculus Runtime 0.8 и подключённый DK2.
2. ChromeVR — мост DK2 ↔ Chromium (com.oculus.dk2.chrome)

Идея: рендерить сцену не в OpenGL-приложении, а в браузере (Babylon.js), а Java только транслирует позу головы по WebSocket. Два режима работы (OperationMode):

    COMPOSITOR — Java захватывает экран браузера (DXGI Desktop Duplication как в OBS, с fallback на GDI BitBlt), заливает в swap-текстуры DK2 и отправляет через ovr_SubmitFrame. Oculus Runtime сам применяет линзовую дисторсию. Браузер может быть где угодно.

    EXTENDED — DK2 выставлен в Windows как второй монитор 1920×1080. Никакого compositor'а и дисторсии: браузер в F11 рендерит стерео-пару напрямую (левая половина экрана — левый глаз, правая — правый). Java только шлёт трекинг.

Ключевые классы:

    Main — выбор режима (--mode=extended|compositor), запуск соответствующего раннера.

    ExtendedModeRunner — трекинг-онли: OvrManager.init() без создания GL-текстур, TrackingBroadcaster + PoseWebSocketServer.

    DxgiCapture — захват экрана через DXGI Desktop Duplication (COM через JNA: IDXGIFactory1, IDXGIOutput1::DuplicateOutput, ID3D11Texture2D, staging-текстура). Top-down BGRA-буфер, GPU-флип при блите.

    ScreenCapture — fallback через GDI BitBlt (bottom-up DIB).

    OvrManager (chrome-версия) — добавляет createScreenTexture, uploadScreenTexture, blitScreenToEyes (GPU-блит левой/правой половины экрана в swap-текстуры глаз через glBlitFramebuffer с учётом screenTopDown).

    TrackingBroadcaster — отдельный поток, опрос ovr_GetTrackingState с частотой ~200 Гц, рассылка в WS.

    PoseWebSocketServer — WebSocket на 127.0.0.1:8765, шлёт JSON: {yaw, pitch, roll, x, y, z, qx, qy, qz, qw, ipd, fov:{up,down,left,right}}.

3. VrDisplayMPU9250 — самодельный шлем

Полностью ручная реализация VR-очков: 7-дюймовый экран + MPU9250/MPU6050 + ESP8266.

    MPU9250_Serial.ino — прошивка ESP8266: чтение MPU6050 (или MPU9250) через I²C, комплементарный фильтр (гироскоп + акселерометр), калибровка покоя 3 секунды, отправка JSON {"pitch":..,"roll":..,"yaw":..} в Serial на 115200 бод. Принимает команды resetYaw, recalibrate, ping.

    SerialTracker — Java-сторона: чтение COM-порта (jSerialComm), склейка строк, парсинг JSON, колбэк на каждый сэмпл. Авто-переподключение при обрыве.

    PoseWebSocketServer (display-версия) — тот же WS-сервер, но проще: пробрасывает сырой JSON от ESP в браузер as-is.

    Main — связывает COM ↔ WebSocket, консольные команды r/c/q.

    www/index.html — Babylon.js-сцена: стерео-рендер (две камеры с IPD), позиция/ориентация шлема из WS, прогулка WASD + стрелки, предсказание позы по скорости.

    panorama_vr.html — панорамный просмотрщик: сфера с текстурой, две камеры на левый/правый глаз, мышь + стрелки + сенсор, тюнинг IPD/FOV/конвергенции/полосы между глазами.

    word_vr.html — 3D-сцена с объектами (арки, платформы, горы), off-axis проекции для стерео, отладочная сетка, режимы mono/swap.

4. driver — драйверы для OculusDK2

Вспомогательные файлы/драйверы, использовавшиеся при реверс-инжиниринге и настройке DK2 (не входят в Java-сборку).
Стек
Компонент	Технологии
Java-раннеры	Java 11 / 21, Maven
Вызов LibOVR	JNA 5.12
OpenGL / окно	LWJGL 3.3.1 (GLFW, OpenGL 3.3)
Захват экрана	DXGI Desktop Duplication (JNA), GDI BitBlt
WebSocket	Java-WebSocket 1.5.3
Serial	jSerialComm 2.11
Прошивка	Arduino (ESP8266), Adafruit MPU6050
Браузер	Babylon.js (CDN)
Как это запускать
SampleLibOVR (Compositor, прямой LibOVR)
bash

mvn package
java -cp target/java-oculus-dk2-1.0-SNAPSHOT.jar com.oculus.dk2.Main

ChromeVR — Compositor
bash

java -cp ... com.oculus.dk2.chrome.Main --mode=compositor

Затем открыть www/index.html в Chrome/Edge, F11. Java захватит экран и отправит в DK2.
ChromeVR — Extended

    Oculus Config Utility → Tools → Advanced → Extended Mode.

    DK2 как второй монитор в Windows.

    java ... com.oculus.dk2.chrome.Main --mode=extended

    Браузер на мониторе DK2, F11.

VrDisplayMPU9250 (самодельный шлем)

    Прошить MPU9250_Serial.ino в ESP8266.

    java ... com.oculus.dk2.display.Main --port=COM7 --baud=115200

    Открыть www/index.html (или panorama_vr.html) в браузере.

Что интересного внутри

    Off-axis проекция из ovrFovPort (асимметричный frustum) — GlUtils.getProjectionMatrix, и то же самое для Babylon.js (makeProjection, rebuildProjections).

    GPU-флип top-down буфера DXGI через отрицательные Y-координаты в glBlitFramebuffer — без копирования на CPU.

    JNA-вызовы COM для DXGI/D3D11 (vtable по индексам, Function.ALT_CONVENTION).

    Реверс ABI ovrHmdDesc / ovrTrackingState / ovrLayerEyeFov — структуры восстановлены вручную под LibOVR 0.8.

    Комплементарный фильтр на ESP для MPU6050: гироскоп интегрируется, акселерометр корректирует pitch/roll, yaw — только гироскоп с компенсацией дрейфа.

    Предсказание позы на стороне браузера (линейная экстраполяция по скорости) и на стороне Java (ovr_GetPredictedDisplayTime).

Ограничения

    LibOVR 0.8 — старая версия, требует установленный Oculus Runtime 0.8 и работающий OVRService.

    DXGI Desktop Duplication работает только на Windows 8+ и только для первичного адаптера/выхода.

    Extended Mode требует ручной настройки в Oculus Config Utility.

    Браузерный рендер не применяет линзовую дисторсию — в Extended Mode её нужно либо не использовать (линзы DK2 сами дают искажение), либо добавлять шейдер баррель-дисторсии.