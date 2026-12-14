package com.xingkeqi.btlogger.utils

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 应用级用户设置。
 *
 * Why:
 * 固定音量开关与目标音量过去只保存在 ViewModel 内存里，App 被杀后即丢失，
 * 且前台服务无法读取。这里统一落到 SharedPreferences，并暴露 StateFlow 供 UI 订阅。
 */
class AppSettings private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _fixedVolumeEnabled = MutableStateFlow(prefs.getBoolean(KEY_FIXED_VOLUME_ENABLED, false))
    val fixedVolumeEnabled: StateFlow<Boolean> = _fixedVolumeEnabled.asStateFlow()

    private val _fixedVolumePercent = MutableStateFlow(
        prefs.getInt(KEY_FIXED_VOLUME_PERCENT, DEFAULT_FIXED_VOLUME_PERCENT).coerceIn(0, 100)
    )
    val fixedVolumePercent: StateFlow<Int> = _fixedVolumePercent.asStateFlow()

    fun setFixedVolumeEnabled(enabled: Boolean) {
        _fixedVolumeEnabled.value = enabled
        prefs.edit().putBoolean(KEY_FIXED_VOLUME_ENABLED, enabled).apply()
    }

    fun setFixedVolumePercent(percent: Int) {
        val resolved = percent.coerceIn(0, 100)
        if (_fixedVolumePercent.value == resolved) return
        _fixedVolumePercent.value = resolved
        prefs.edit().putInt(KEY_FIXED_VOLUME_PERCENT, resolved).apply()
    }

    private val _dualEarDevices = MutableStateFlow(prefs.getStringSet(KEY_DUAL_EAR_DEVICES, null).orEmpty().toSet())

    /**
     * 开启 SOUNDPEATS 私有协议读取左右耳电量的设备（MAC）。
     *
     * Why: 读取通道与 SOUNDPEATS App 互斥，只在测试需要时按设备打开；前台服务订阅它，开关后立即开始或停止读取。
     */
    val dualEarDevices: StateFlow<Set<String>> = _dualEarDevices.asStateFlow()

    fun setDualEarEnabled(mac: String, enabled: Boolean) {
        _dualEarDevices.update { current -> if (enabled) current + mac else current - mac }
        prefs.edit().putStringSet(KEY_DUAL_EAR_DEVICES, _dualEarDevices.value).apply()
    }

    private val _autoResumePlaybackEnabled =
        MutableStateFlow(prefs.getBoolean(KEY_AUTO_RESUME_PLAYBACK_ENABLED, false))

    /**
     * 播放中断后自动续播。
     *
     * Why: 续航测试要一直播放到耳机没电，中途被暂停整晚的结果就作废；默认关闭，
     * 打开后测试同事手动暂停也会被续播，只在测试期间打开。
     */
    val autoResumePlaybackEnabled: StateFlow<Boolean> = _autoResumePlaybackEnabled.asStateFlow()

    fun setAutoResumePlaybackEnabled(enabled: Boolean) {
        _autoResumePlaybackEnabled.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_RESUME_PLAYBACK_ENABLED, enabled).apply()
    }

    private val _keepScreenOn = MutableStateFlow(prefs.getBoolean(KEY_KEEP_SCREEN_ON, true))

    /**
     * App 在前台时保持屏幕常亮、不自动锁屏。
     *
     * Why: 续航测试时常把手机放在一旁看详情页的实时电量，自动锁屏后既看不到数据，
     * 部分系统还会在锁屏后更快地收紧后台；默认开启，可在“后台运行设置”里关闭。
     */
    val keepScreenOn: StateFlow<Boolean> = _keepScreenOn.asStateFlow()

    fun setKeepScreenOn(enabled: Boolean) {
        _keepScreenOn.value = enabled
        prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply()
    }

    private val _keepAliveSuggestionDismissed =
        MutableStateFlow(prefs.getBoolean(KEY_KEEP_ALIVE_SUGGESTION_DISMISSED, false))

    /** 用户关掉了列表页“建议完成后台运行设置”的提示；之后只在检测到中断时再提示 */
    val keepAliveSuggestionDismissed: StateFlow<Boolean> = _keepAliveSuggestionDismissed.asStateFlow()

    fun dismissKeepAliveSuggestion() {
        _keepAliveSuggestionDismissed.value = true
        prefs.edit().putBoolean(KEY_KEEP_ALIVE_SUGGESTION_DISMISSED, true).apply()
    }

    /**
     * 用户选择“跳过此版本”的 tag；启动时的自动检查不再提示该版本，手动检查仍会提示
     */
    var skippedUpdateTag: String?
        get() = prefs.getString(KEY_SKIPPED_UPDATE_TAG, null)
        set(value) {
            prefs.edit().putString(KEY_SKIPPED_UPDATE_TAG, value).apply()
        }

    private val _testProfile = MutableStateFlow(
        TestProfile(
            sampleId = prefs.getString(KEY_TEST_SAMPLE_ID, null).orEmpty(),
            firmwareVersion = prefs.getString(KEY_TEST_FIRMWARE_VERSION, null).orEmpty(),
            volumePercent = prefs.getInt(KEY_TEST_VOLUME_PERCENT, UNSET_TEST_VOLUME).takeIf { it in 0..100 },
            ancMode = prefs.getString(KEY_TEST_ANC_MODE, null)
                ?.let { name -> AncMode.entries.firstOrNull { it.name == name } },
            roomTemperature = prefs.getString(KEY_TEST_ROOM_TEMPERATURE, null).orEmpty(),
            tester = prefs.getString(KEY_TEST_TESTER, null).orEmpty(),
            note = prefs.getString(KEY_TEST_NOTE, null).orEmpty()
        )
    )

    /**
     * 续航测试档案：样机编号、固件、设定音量、降噪模式、室温等固定条件。
     *
     * Why: 导出时写进“测试信息”页，报告才说清当时是在什么条件下测的；
     * 前台服务不需要它，只在设置弹框与导出时读取，因此一次性读出、整体保存即可。
     */
    val testProfile: StateFlow<TestProfile> = _testProfile.asStateFlow()

    fun setTestProfile(profile: TestProfile) {
        _testProfile.value = profile
        prefs.edit()
            .putString(KEY_TEST_SAMPLE_ID, profile.sampleId)
            .putString(KEY_TEST_FIRMWARE_VERSION, profile.firmwareVersion)
            .putInt(KEY_TEST_VOLUME_PERCENT, profile.volumePercent ?: UNSET_TEST_VOLUME)
            .putString(KEY_TEST_ANC_MODE, profile.ancMode?.name)
            .putString(KEY_TEST_ROOM_TEMPERATURE, profile.roomTemperature)
            .putString(KEY_TEST_TESTER, profile.tester)
            .putString(KEY_TEST_NOTE, profile.note)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "bt_logger_settings"
        private const val KEY_FIXED_VOLUME_ENABLED = "fixed_volume_enabled"
        private const val KEY_FIXED_VOLUME_PERCENT = "fixed_volume_percent"
        private const val KEY_SKIPPED_UPDATE_TAG = "skipped_update_tag"
        private const val KEY_DUAL_EAR_DEVICES = "dual_ear_devices"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_AUTO_RESUME_PLAYBACK_ENABLED = "auto_resume_playback_enabled"
        private const val KEY_KEEP_ALIVE_SUGGESTION_DISMISSED = "keep_alive_suggestion_dismissed"
        private const val KEY_TEST_SAMPLE_ID = "test_sample_id"
        private const val KEY_TEST_FIRMWARE_VERSION = "test_firmware_version"
        private const val KEY_TEST_VOLUME_PERCENT = "test_volume_percent"
        private const val KEY_TEST_ANC_MODE = "test_anc_mode"
        private const val KEY_TEST_ROOM_TEMPERATURE = "test_room_temperature"
        private const val KEY_TEST_TESTER = "test_tester"
        private const val KEY_TEST_NOTE = "test_note"

        /** 测试档案里“未填音量”的存储值：SharedPreferences 存不了 null 的 Int */
        private const val UNSET_TEST_VOLUME = -1

        const val DEFAULT_FIXED_VOLUME_PERCENT = 60

        @Volatile
        private var instance: AppSettings? = null

        fun get(context: Context): AppSettings {
            return instance ?: synchronized(this) {
                instance ?: AppSettings(context).also { instance = it }
            }
        }
    }
}
