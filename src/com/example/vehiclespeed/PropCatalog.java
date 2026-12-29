package com.example.vehiclespeed;

// 车机属性注册表（来源：车机属性文档「部分属性.txt」，v1.23）。
// 每个 Entry 是一个可直接操作的「目标」：
//   - 全局属性 = 1 个条目（areaId=0）
//   - 多区域属性（如车门状态）按 areaId 展开成多个条目，条目名拼上区域
// 新增属性只需在 ALL 里加一行。
public final class PropCatalog {

    private PropCatalog() {
    }

    /** 域标识 */
    public static final int DOMAIN_VEHICLE = 0;
    public static final int DOMAIN_AUDIO = 1;
    /** v1.37 媒体域：本地播放音频（安卓原生 MediaPlayer，引擎进程内执行） */
    public static final int DOMAIN_PLAY = 2;
    /** v1.43 按键域：方向盘/物理按键监听（HW_KEY_INPUT，按下沿触发） */
    public static final int DOMAIN_KEY = 3;
    /** v1.47 TTS 域：车机语音播报（App 绑定思必驰 AISpeechServices 执行） */
    public static final int DOMAIN_TTS = 4;
    /** v3.68 媒体域：媒体控制（下一曲/上一曲/播放暂停，引擎派发媒体键） */
    public static final int DOMAIN_MEDIA = 5;
    /** v3.106 应用域：打开/关闭第三方应用（伪条目，audioSet 携带包名） */
    public static final int DOMAIN_APP = 6;

    /** v1.37 编辑器分类（类别 -> 项目 两级联动） */
    public static final String G_VEH = "车辆控制";
    public static final String G_ENERGY = "能量状态";
    public static final String G_AUDIO = "音频";
    public static final String G_MEDIA = "媒体";
    public static final String G_KEY = "按键";

    public static final class Entry {
        public final String label;     // 显示名（多区域已拼入区域名）
        public final String name;      // HZ_XXX
        public final long propId;      // 十进制 propId（audio 域无意义，填 0）
        public final int areaId;       // 区域（0=全局）
        public final boolean isFloat;  // true=FLOAT，false=INT32
        public final String enumSpec;  // "0=OFF,1=ON"；无枚举为 null
        public final int domain;       // DOMAIN_VEHICLE / DOMAIN_AUDIO
        public final String audioSet;  // audio 域：set 方法名（如 "setPersonalAVAS"）
        public final String audioGet;  // audio 域：get 方法名；null=HAL 未提供读取（只写）

        Entry(String label, String name, long propId, int areaId,
              boolean isFloat, String enumSpec) {
            this(label, name, propId, areaId, isFloat, enumSpec,
                    DOMAIN_VEHICLE, null, null);
        }

        Entry(String label, String name, long propId, int areaId,
              boolean isFloat, String enumSpec,
              int domain, String audioSet, String audioGet) {
            this.label = label;
            this.name = name;
            this.propId = propId;
            this.areaId = areaId;
            this.isFloat = isFloat;
            this.enumSpec = enumSpec;
            this.domain = domain;
            this.audioSet = audioSet;
            this.audioGet = audioGet;
        }

        public boolean isAudio() {
            return domain == DOMAIN_AUDIO;
        }

        public boolean isPlay() {
            return domain == DOMAIN_PLAY;
        }

        public boolean isTts() {
            return domain == DOMAIN_TTS;
        }

        public boolean isKey() {
            return domain == DOMAIN_KEY;
        }

        /** v3.68 媒体控制条目（无参数，method 在 audioSet：next/prev/playpause） */
        public boolean isMediaCtrl() {
            return domain == DOMAIN_MEDIA;
        }

        /** v3.106 打开/关闭应用条目（包名在 audioSet，name 前缀 app_/kill_ 区分） */
        public boolean isApp() {
            return domain == DOMAIN_APP;
        }

        public String hex() {
            return "0x" + Long.toHexString(propId);
        }
    }

    // ---------------- 全部可操作条目 ----------------
    private static final Entry[] ALL = {
            // ---- 车控域（vehicle HAL）----
            new Entry("驾驶模式", "HZ_DRIVE_MODE_SET", 557844010L, 0,
                    false, "1=节能,2=运动,3=舒适"),
            new Entry("无线充电开关", "HZ_WPC_ON", 557846273L, 0,
                    false, "0=OFF,1=ON"),
            new Entry("后雾灯开关", "HZ_REAR_FOG_LAMP_ON", 557843759L, 0,
                    false, "0=OFF,1=ON"),
            new Entry("尾门开启开关", "HZ_REAR_DOOR_ON", 557843800L, 0,
                    false, "0=OFF,1=ON"),
            new Entry("外后视镜展开/折叠开关", "HZ_MIRROR_EXPEN_ON", 557843779L, 0,
                    false, "0=OFF(展开),1=ON(折叠)"),
            new Entry("能量回收等级设置", "HZ_ENERGY_REC_LEVEL_SET", 557844014L, 0,
                    false, "1=弱,2=中,3=强"),
            new Entry("制动风格设置", "HZ_BRAKE_STYLE_SET", 557844929L, 0,
                    false, "0=舒适,1=正常,2=运动"),
            new Entry("转向助力模式设置", "HZ_EPS_MODE_SET", 557844928L, 0,
                    false, "0=预留值,1=舒适,2=标准,3=运动"),
            new Entry("档位", "HZ_GEAR_STATUS", 557844012L, 0,
                    false, "0=维持,1=P,2=R,3=N,4=D,5=S"),
            new Entry("蓝牙钥匙电量值", "HZ_BEC_BLE_SMART_KEY_BATTERY_LEVEL", 559940943L, 0,
                    true, null),
            new Entry("电能量", "HZ_ENERGY_ELC", 559941241L, 0,
                    true, null),
            new Entry("能量状态", "HZ_BMS8_STATEOFENERGY", 559941213L, 0,
                    true, null),
            // 车门状态：多区域属性展开（1=前排左 4=前排右 16=后排左 64=后排右）
            new Entry("车门状态·前排左侧", "HZ_DDCU1_DOORAJAR", 641729875L, 1,
                    false, "0=关闭,1=二次开门,2=打开,3=未知"),
            new Entry("车门状态·前排右侧", "HZ_DDCU1_DOORAJAR", 641729875L, 4,
                    false, "0=关闭,1=二次开门,2=打开,3=未知"),
            new Entry("车门状态·后排左侧", "HZ_DDCU1_DOORAJAR", 641729875L, 16,
                    false, "0=关闭,1=二次开门,2=打开,3=未知"),
            new Entry("车门状态·后排右侧", "HZ_DDCU1_DOORAJAR", 641729875L, 64,
                    false, "0=关闭,1=二次开门,2=打开,3=未知"),
            // v1.69 追加（来源：用户提供「部分属性.txt」）：仪表/情景/电源/车门命令/占座/安全带
            new Entry("仪表显示模式", "HZ_ICU_DISPLAY_MODE_SET", 557846341L, 0,
                    false, "0=无操作,1=标准,2=简洁,3=关闭"),
            new Entry("用户情景模式设置", "HZ_USER_SCENE_MODE_SET", 557846396L, 0,
                    false, "0=无情景模式,1=赛道,2=洗车,3=陪伴,4=宠物,5=临停/露营(不下电)"),
            new Entry("电源模式", "HZ_POWER_MODE", 557844094L, 0,
                    false, "0=OFF关断/下电,1=ACC附件供电,2=ON上电/Ready,3=CRANK点火启动"),
            new Entry("车门控制命令", "HZ_BDCS2_DOORLOCKCMD", 557843862L, 0,
                    false, "0=不动作,1=整车解锁,2=整车上锁,3=主驾门解锁"),
            // 乘客有人判断：多区域（1=前排左侧(仅S) 4=前排右侧 16=后排左 32=后排中 64=后排右）
            new Entry("乘客有人判断·前排左侧(仅S)", "HZ_SET_PASSENGER_STATUS", 624952899L, 1,
                    false, "0=已占座,1=未占座"),
            new Entry("乘客有人判断·前排右侧", "HZ_SET_PASSENGER_STATUS", 624952899L, 4,
                    false, "0=已占座,1=未占座"),
            new Entry("乘客有人判断·后排左侧", "HZ_SET_PASSENGER_STATUS", 624952899L, 16,
                    false, "0=已占座,1=未占座"),
            new Entry("乘客有人判断·后排中间", "HZ_SET_PASSENGER_STATUS", 624952899L, 32,
                    false, "0=已占座,1=未占座"),
            new Entry("乘客有人判断·后排右侧", "HZ_SET_PASSENGER_STATUS", 624952899L, 64,
                    false, "0=已占座,1=未占座"),
            // 安全带状态：多区域（1=前排左侧 4=前排右侧）
            new Entry("安全带状态·前排左侧", "HZ_BUCKLE_STATUS", 624952957L, 1,
                    false, "0=已系上,1=未系上,2=有错误,3=未配置"),
            new Entry("安全带状态·前排右侧", "HZ_BUCKLE_STATUS", 624952957L, 4,
                    false, "0=已系上,1=未系上,2=有错误,3=未配置"),
            // v1.73 追加（来源：用户提供「部分属性.txt」第二批，剔除已入库 4 条）
            new Entry("MCU电源状态", "HZ_POWER_MCU_MODE", 557846324L, 0,
                    false, "0=关机,1=后台启动,2=1小时模式,3=弱电/受限,4=TOD模式,5=正常运行,6=待机,7=预睡眠,8=FOTA,9=SOC断电,10=SOC休眠"),
            new Entry("低压电源管理模式", "HZ_POWER_MANAGER_MODE", 557843786L, 0,
                    false, "0=下电,1=上电(工厂),2=上电(5分钟),3=上电(120分钟),4=上电(宠物照看),5=上电(OTA),6=上电(远程控制),7=启动,8=RUNNING,9=上电(Guard哪吒卫士),10=上电(Biological),11=NOT_POWER_OFF,255=无效值"),
            new Entry("驻车温度保持(锁车不下电)", "HZ_CAR_TEMP_HOLD_MODE_SET", 557846458L, 0,
                    false, "0=关闭,1=开启"),
            new Entry("空调电源开关", "HZ_HVAC_POWER_ON", 557843739L, 0,
                    false, "0=OFF,1=ON"),
            new Entry("抬头显示开关", "HZ_HUD_ON", 557846308L, 0,
                    false, "0=OFF,1=ON"),
            new Entry("仪表亮度手动调节", "HZ_ICU_BACKLIGHT_LEVEL", 557846366L, 0,
                    false, "0=无动作,1=1档,2=2档,3=3档,4=4档,5=5档,6=6档,7=7档,8=8档,9=9档,10=10档"),
            new Entry("副屏亮度开关", "HZ_VICESCREEN_BACKLIGHT_ON", 557846330L, 0,
                    false, "0=OFF,1=ON"),
            new Entry("主屏背光开关", "HZ_MAINSCREEN_BACKLIGHT_ON", 557846329L, 0,
                    false, "0=OFF,1=ON"),
            new Entry("氛围灯开关", "HZ_ALH_ON", 557843769L, 0,
                    false, "0=OFF,1=ON"),
            new Entry("中控锁状态", "HZ_CENTER_LOCK_ON", 557843792L, 0,
                    false, "0=解锁,1=上锁"),
            new Entry("外部解闭锁成功状态", "HZ_EXTERNAL_LOCK_STATUS", 557845647L, 0,
                    false, "0=脉冲空闲,1=解锁成功脉冲,2=闭锁成功脉冲,3=预留值"),
            new Entry("车门锁状态", "HZ_DOOR_LOCK_STATUS", 557843948L, 0,
                    false, null),
            new Entry("双闪灯状态", "HZ_HAZARD_LAMP_STATUS", 557843856L, 0,
                    false, "0=未激活,1=激活"),
            new Entry("近光灯状态", "HZ_LOW_BEAN_STATUS", 557843760L, 0,
                    false, "0=未激活,1=激活"),
            new Entry("组合灯光开关", "HZ_OUT_LAMP_CONTROL_SET", 557843765L, 0,
                    false, "0=关闭,1=自动大灯,2=位置灯,3=近光灯"),
            new Entry("远光灯状态", "HZ_HIGHT_BEAN_STATUS", 557843761L, 0,
                    false, "0=关闭,1=开启"),
            new Entry("车速状态", "HZ_SPEED_STATUS", 559941197L, 0,
                    true, null),
            new Entry("动力电池SOC", "HZ_STATE_CHARGE", 559941152L, 0,
                    true, null),
            // ---- 音频域（IHzAudioControl DSP HAL，set/get 方法名来自 car_service 反编译实测 code 表）----
            new Entry("[音]行人提示音源 PersonalAVAS", "PERSONAL_AVAS", 0L, 0,
                    false, "0=常规,1=媒体,2=提示音,3=麦克风",
                    DOMAIN_AUDIO, "setPersonalAVAS", null),
            new Entry("[音]AVAS提示音模式", "AVAS_MODE", 0L, 0,
                    false, "0=OFF,1=科技,2=运动,3=跑车",
                    DOMAIN_AUDIO, "setAVASMode", "getAVASMode"),
            new Entry("[音]声场模式 SoundStage", "SOUND_STAGE", 0L, 0,
                    false, "0=主驾,1=全车,2=隐私,3=副驾,4=关闭天空声道",
                    DOMAIN_AUDIO, "setSoundStage", "getSoundStage"),
            new Entry("[音]音效EQ模式", "HOZON_EQ_MODE", 0L, 0,
                    false, "0=HIFI,1=纯净,2=低音,3=影院",
                    DOMAIN_AUDIO, "setHozonEQMode", null),
            new Entry("[音]迎宾音模式", "WELCOME_MODE", 0L, 0,
                    false, "0=OFF,1=灵动,2=活泼,3=智慧",
                    DOMAIN_AUDIO, "setWelcomeSoundMode", null),
            new Entry("[音]引擎声浪模式 ESE", "ESE_MODE", 0L, 0,
                    false, "0=OFF,1=跑车,2=太空舱,3=涡轮",
                    DOMAIN_AUDIO, "setESEMode", null),
            // ---- 媒体域（v1.37：本地播放音频，安卓原生 MediaPlayer，usage 选通道）----
            new Entry("[媒]本地播放音频", "LOCAL_PLAY", 0L, 0,
                    false, "1=媒体,5=提示",
                    DOMAIN_PLAY, null, null),
            // ---- v3.68 媒体控制（无参数，method 走 audioSet：next/prev/playpause）----
            new Entry("[媒]下一曲", "MEDIA_NEXT", 0L, 0,
                    false, null,
                    DOMAIN_MEDIA, "next", null),
            new Entry("[媒]上一曲", "MEDIA_PREV", 0L, 0,
                    false, null,
                    DOMAIN_MEDIA, "prev", null),
            new Entry("[媒]播放/暂停", "MEDIA_PLAYPAUSE", 0L, 0,
                    false, null,
                    DOMAIN_MEDIA, "playpause", null),
            // ---- TTS 域（v1.47：车机语音播报，App 绑定思必驰语音服务执行）----
            // 值框填播报文本；优先级走快选（0=P0 最高 ~ 3=P3，对应 PrioritySpeakInfo.PRIORITY_V2_*）
            new Entry("[语]TTS语音播报", "VOICE_TTS", 0L, 0,
                    false, "0=P0最高,1=P1,2=P2,3=P3",
                    DOMAIN_TTS, null, null),
            // ---- 按键域（v1.43：方向盘/物理按键；v1.45 改 evdev 直读语义）----
            // 触发值 = 厂商扫描码（uinput 注入的 evdev 原始键值，如 0x30c=780），
            // 不是 Android keycode；捕获直录是唯一可靠录入方式（编辑器「捕获」按钮）
            new Entry("[键]方向盘/物理按键", "HW_KEY_INPUT", 289475088L, 0,
                    false, null,
                    DOMAIN_KEY, null, null),
    };

    public static Entry[] all() {
        return ALL;
    }

    /** v1.37：条目所属编辑器分类（能量状态类名单制，其余 vehicle=车辆控制） */
    public static String groupOf(Entry e) {
        if (e.isKey()) {
            return G_KEY;
        }
        if (e.isPlay() || e.isTts() || e.isMediaCtrl() || e.isApp()) {
            return G_MEDIA;
        }
        if (e.isAudio()) {
            return G_AUDIO;
        }
        if ("HZ_ENERGY_ELC".equals(e.name)
                || "HZ_BMS8_STATEOFENERGY".equals(e.name)
                || "HZ_STATE_CHARGE".equals(e.name)
                || "HZ_BEC_BLE_SMART_KEY_BATTERY_LEVEL".equals(e.name)) {
            return G_ENERGY;
        }
        return G_VEH;
    }

    public static Entry get(int pos) {
        if (pos < 0 || pos >= ALL.length) {
            return ALL[0];
        }
        return ALL[pos];
    }

    /** 值 -> 枚举含义；无枚举或不匹配返回 null */
    public static String enumLabel(Entry e, String val) {
        if (e.enumSpec == null || val == null) {
            return null;
        }
        String v = val.trim();
        for (String pair : e.enumSpec.split(",")) {
            int eq = pair.indexOf('=');
            if (eq < 0) {
                continue;
            }
            if (pair.substring(0, eq).trim().equals(v)) {
                return pair.substring(eq + 1).trim();
            }
        }
        return null;
    }

    /** 枚举说明文本（提示输入用） */
    public static String enumHint(Entry e) {
        return e.enumSpec == null ? null : e.enumSpec.replace(",", "，");
    }

    /** 该条目的订阅参数 JSON（ON_CHANGE 用 sampleRate=0） */
    public static String subJson(Entry e) {
        return "[{\"prop\":" + e.propId + ",\"areaId\":" + e.areaId + ",\"sampleRate\":0}]";
    }
}
