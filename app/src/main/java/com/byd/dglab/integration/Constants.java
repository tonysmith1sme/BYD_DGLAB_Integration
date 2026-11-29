package com.byd.dglab.integration;

/**
 * 常量定义类
 * 包含所有协议常量、服务器配置和数据范围定义
 */
public class Constants {

    // ==================== 网络配置 ====================
    /** 本地控制服务默认地址 */
    public static final String SOCKET_SERVER_URL = "ws://0.0.0.0:9999";

    /** 本地控制服务默认绑定地址 */
    public static final String SOCKET_SERVER_BIND_HOST = "0.0.0.0";

    /** 本地控制服务默认端口 */
    public static final int DG_LAB_SOCKET_SERVER_PORT = 9999;

    /** 二维码前缀 */
    public static final String QR_CODE_PREFIX = "https://dungeon-lab.cn/s/?v=1&action=socket&url=";

    /** 连接超时时间（毫秒） */
    public static final int CONNECTION_TIMEOUT_MS = 10000;

    // ==================== 数据范围 ====================
    /** 强度最小值 */
    public static final int INTENSITY_MIN = 0;

    /** 强度最大值 */
    public static final int INTENSITY_MAX = 200;

    /** 频率最小值（Hz） */
    public static final int FREQUENCY_MIN = 10;

    /** 频率最大值（Hz） */
    public static final int FREQUENCY_MAX = 240;

    /** 车速最小值（km/h） */
    public static final int SPEED_MIN = 0;

    /** 车速最大值（km/h） */
    public static final int SPEED_MAX = 200;

    // ==================== 转换参数 ====================
    /** 低速段结束车速（km/h） */
    public static final int LOW_SPEED_THRESHOLD = 30;

    /** 中速段结束车速（km/h） */
    public static final int MEDIUM_SPEED_THRESHOLD = 80;

    /** 高速段结束车速（km/h） */
    public static final int HIGH_SPEED_THRESHOLD = 120;

    /** 低速段强度范围 */
    public static final int[] LOW_SPEED_INTENSITY_RANGE = {0, 50};

    /** 中速段强度范围 */
    public static final int[] MEDIUM_SPEED_INTENSITY_RANGE = {50, 120};

    /** 高速段强度范围 */
    public static final int[] HIGH_SPEED_INTENSITY_RANGE = {120, 200};

    /** 低速段频率范围 */
    public static final int[] LOW_SPEED_FREQUENCY_RANGE = {10, 30};

    /** 中速段频率范围 */
    public static final int[] MEDIUM_SPEED_FREQUENCY_RANGE = {30, 80};

    /** 高速段频率范围 */
    public static final int[] HIGH_SPEED_FREQUENCY_RANGE = {80, 150};

    // ==================== 车速数据源模式 ====================
    /** 只使用GPS数据源 */
    public static final int DATA_SOURCE_GPS_ONLY = 0;

    /** 优先使用BYD车机系统，无法使用时降级到GPS */
    public static final int DATA_SOURCE_BYD_AUTO = 1;

    /** 只使用BYD车机系统 */
    public static final int DATA_SOURCE_BYD_ONLY = 2;

    /** 默认数据源模式 */
    public static final int DEFAULT_DATA_SOURCE_MODE = DATA_SOURCE_GPS_ONLY;

    /** SharedPreferences中数据源模式的键 */
    public static final String PREF_DATA_SOURCE_MODE = "data_source_mode";

    /** SharedPreferences中WebSocket地址的键 */
    public static final String PREF_WEBSOCKET_URL = "websocket_url";

    /** SharedPreferences中是否启用Root权限自动授权 */
    public static final String PREF_ROOT_GRANT_ENABLED = "root_grant_enabled";

    // ==================== 其他常量 ====================
    /** 日志标签 */
    public static final String LOG_TAG = "BYD_DGLAB";

    /** 数据平滑窗口大小 */
    public static final int SMOOTHING_WINDOW_SIZE = 5;

    /** 更新间隔（毫秒） */
    public static final int UPDATE_INTERVAL_MS = 1000;

    /** 波形节流最小发送间隔（毫秒） */
    public static final long WAVEFORM_THROTTLE_INTERVAL_MS = 3000L;

    /** 波形节流触发所需的强度变化阈值 */
    public static final int WAVEFORM_THROTTLE_INTENSITY_DELTA = 8;

    /** 波形持续时间默认值（秒） */
    public static final int WAVEFORM_DURATION_DEFAULT_SECONDS = 5;

    /** 波形持续时间最小值（秒） */
    public static final int WAVEFORM_DURATION_MIN_SECONDS = 1;

    /** 波形持续时间最大值（秒） */
    public static final int WAVEFORM_DURATION_MAX_SECONDS = 30;

    /** 手动测试波形时的最小强度 */
    public static final int WAVEFORM_TEST_MIN_INTENSITY = 20;

    // ==================== 波形预设 ====================
    public static final String WAVEFORM_A = "[\"0A0A0A0A00000000\",\"0A0A0A0A0A0A0A0A\",\"0A0A0A0A14141414\",\"0A0A0A0A1E1E1E1E\",\"0A0A0A0A28282828\",\"0A0A0A0A32323232\",\"0A0A0A0A3C3C3C3C\",\"0A0A0A0A46464646\",\"0A0A0A0A50505050\",\"0A0A0A0A5A5A5A5A\",\"0A0A0A0A64646464\"]";
    public static final String WAVEFORM_B = "[\"0A0A0A0A00000000\",\"0D0D0D0D0F0F0F0F\",\"101010101E1E1E1E\",\"1313131332323232\",\"1616161641414141\",\"1A1A1A1A50505050\",\"1D1D1D1D64646464\",\"202020205A5A5A5A\",\"2323232350505050\",\"262626264B4B4B4B\",\"2A2A2A2A41414141\"]";
    public static final String WAVEFORM_C = "[\"4A4A4A4A64646464\",\"4545454564646464\",\"4040404064646464\",\"3B3B3B3B64646464\",\"3636363664646464\",\"3232323264646464\",\"2D2D2D2D64646464\",\"2828282864646464\",\"2323232364646464\",\"1E1E1E1E64646464\",\"1A1A1A1A64646464\"]";
}