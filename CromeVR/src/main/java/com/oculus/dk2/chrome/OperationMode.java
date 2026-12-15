package com.oculus.dk2.chrome;

/**
 * Режим работы моста DK2 <-> Chromium.
 */
public enum OperationMode {

    /**
     * Direct / Compositor mode (по умолчанию).
     *
     *   - Java захватывает экран браузера (DXGI/BitBlt)
     *   - Заливает в swap-текстуры DK2
     *   - ovr_SubmitFrame применяет линзовую дисторсию
     *   - Браузер может быть где угодно; DK2 управляется Oculus runtime
     */
    COMPOSITOR,

    /**
     * Extended Mode.
     *
     *   - DK2 виден в Windows как обычный монитор 1920x1080 (второй экран)
     *   - Никакого Oculus compositor: ovr_SubmitFrame не вызывается,
     *     линзовая дисторсия не применяется
     *   - Браузер запускается в F11 на мониторе DK2, рендерит стерео-пару
     *   - Java предоставляет только трекинг головы через WebSocket
     *   - Требует: OVRService работает (для IMU), но DK2 установлен
     *     в Extended Mode через Oculus Config Utility
     */
    EXTENDED
}