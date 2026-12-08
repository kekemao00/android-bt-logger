package com.xingkeqi.btlogger.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow


@Dao
interface DeviceDao {
    /**
     * 插入设备，如果设备已存在则忽略
     * 使用 Upsert 以便同步刷新最新编解码缓存，同时保持外键关系不被破坏
     */
    @Upsert
    suspend fun insert(device: Device)

    @Query("SELECT * FROM devices")
    fun getAllDevices(): Flow<List<Device>>

    @Query(
        """
        SELECT
            devices.mac AS mac,
            devices.name AS name,
            devices.device_type AS deviceType,
            devices.bluetooth_version AS bluetoothVersion,
            devices.uuids AS uuids,
            devices.latest_phone_supported_codecs AS latestPhoneSupportedCodecs,
            devices.latest_negotiable_codecs AS latestNegotiableCodecs,
            devices.latest_active_codec AS latestActiveCodec,
            MIN(device_connection_records.timestamp) AS firstRecordTime,
            MAX(device_connection_records.timestamp) AS lastRecordTime,
            (
                SELECT MIN(session_record.timestamp)
                FROM device_connection_records AS session_record
                WHERE session_record.device_mac = devices.mac
                    AND session_record.event_type = 'CONNECTED'
                    AND session_record.timestamp > COALESCE(
                        (
                            SELECT MAX(disconnect_record.timestamp)
                            FROM device_connection_records AS disconnect_record
                            WHERE disconnect_record.device_mac = devices.mac
                                AND disconnect_record.event_type = 'DISCONNECTED'
                        ),
                        0
                    )
            ) AS connectedSince,
            (
                SELECT latest_record.connect_state
                FROM device_connection_records AS latest_record
                WHERE latest_record.device_mac = devices.mac
                ORDER BY latest_record.timestamp DESC, latest_record.id DESC
                LIMIT 1
            ) AS connectState
        FROM devices
        INNER JOIN device_connection_records
            ON devices.mac = device_connection_records.device_mac
        GROUP BY devices.mac
        ORDER BY lastRecordTime DESC
        """
    )
    fun getDeviceInfosWithConnectionRecords(): Flow<List<DeviceInfo>>

    @Query("SELECT * FROM devices WHERE mac = :mac")
    fun getDeviceByMac(mac: String): Flow<Device>

    @Query("SELECT * FROM devices WHERE mac = :mac LIMIT 1")
    suspend fun getDeviceByMacSnapshot(mac: String): Device?

    @Query("DELETE  FROM devices WHERE mac = :mac")
    suspend fun deleteDeviceByMac(mac: String)

    @Query("DELETE FROM devices")
    suspend fun deleteAll()
}

/**
 * 设备与记录联合操作 DAO
 * 提供事务保护的删除操作
 */
@Dao
abstract class DeviceWithRecordsDao {
    @Query("DELETE FROM device_connection_records WHERE device_mac = :mac")
    abstract suspend fun deleteRecordsByMac(mac: String)

    @Query("DELETE FROM devices WHERE mac = :mac")
    abstract suspend fun deleteDeviceByMac(mac: String)

    /**
     * 事务删除设备及其所有记录
     * 确保数据一致性
     */
    @Transaction
    open suspend fun deleteDeviceWithRecords(mac: String) {
        deleteRecordsByMac(mac)
        deleteDeviceByMac(mac)
    }

    @Query("DELETE FROM device_connection_records")
    abstract suspend fun deleteAllRecords()

    @Query("DELETE FROM devices")
    abstract suspend fun deleteAllDevices()

    /**
     * 事务清空全部数据，避免记录与设备分两次删除时 UI 看到中间态
     */
    @Transaction
    open suspend fun deleteAll() {
        deleteAllRecords()
        deleteAllDevices()
    }
}

@Dao
interface RecordDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(connectionRecord: DeviceConnectionRecord)

    @Insert
    suspend fun insertAll(records: List<DeviceConnectionRecord>)

    /**
     * 导入去重：导出表格的时间只精确到秒，因此按同一秒内、同设备、同事件判断是否已存在
     */
    @Query(
        "SELECT COUNT(*) FROM device_connection_records WHERE device_mac = :mac " +
            "AND event_type = :eventType AND timestamp >= :fromInclusive AND timestamp < :toExclusive"
    )
    suspend fun countRecordsInRange(mac: String, eventType: String, fromInclusive: Long, toExclusive: Long): Int

    @Update
    suspend fun update(connectionRecord: DeviceConnectionRecord)

    @Query("SELECT * FROM device_connection_records WHERE device_mac = :deviceMac ORDER BY timestamp DESC")
    fun getRecordsByDeviceMac(deviceMac: String): Flow<List<DeviceConnectionRecord>>

    @Query(
        """
        SELECT *
        FROM device_connection_records
        WHERE device_mac = :deviceMac
            AND connect_state = :connectState
        ORDER BY timestamp DESC, id DESC
        LIMIT 1
        """
    )
    suspend fun getLatestRecordSnapshotByConnectState(
        deviceMac: String,
        connectState: Int
    ): DeviceConnectionRecord?

    /**
     * 最近一条连接/断开状态记录（忽略编解码与电量采样），用于判断设备在库中的最新连接状态
     */
    @Query(
        """
        SELECT *
        FROM device_connection_records
        WHERE device_mac = :deviceMac
            AND event_type IN ('CONNECTED', 'DISCONNECTED')
        ORDER BY timestamp DESC, id DESC
        LIMIT 1
        """
    )
    suspend fun getLatestConnectionStateRecord(deviceMac: String): DeviceConnectionRecord?

    /**
     * 库中最新连接状态仍为“已连接”的设备，每台设备返回它最近一条连接/断开状态记录。
     *
     * Why: 服务被系统杀掉期间耳机断开收不到广播，重启后要找出这些停在“已连接”的设备补记断开。
     */
    @Query(
        """
        SELECT *
        FROM device_connection_records AS record
        WHERE record.connect_state = 2
            AND record.id = (
                SELECT latest.id
                FROM device_connection_records AS latest
                WHERE latest.device_mac = record.device_mac
                    AND latest.event_type IN ('CONNECTED', 'DISCONNECTED')
                ORDER BY latest.timestamp DESC, latest.id DESC
                LIMIT 1
            )
        """
    )
    suspend fun getDevicesStillConnectedInRecords(): List<DeviceConnectionRecord>

    @Query(
        """
        SELECT *
        FROM device_connection_records
        WHERE device_mac = :deviceMac
            AND event_type = :eventType
            AND connect_state = :connectState
        ORDER BY timestamp DESC, id DESC
        LIMIT 1
        """
    )
    suspend fun getLatestRecordSnapshotByEventAndState(
        deviceMac: String,
        eventType: String,
        connectState: Int
    ): DeviceConnectionRecord?

    @Query(
        """
        SELECT
            devices.mac AS mac,
            devices.name AS name,
            devices.device_type AS deviceType,
            devices.bluetooth_version AS bluetoothVersion,
            devices.uuids AS uuids,
            devices.bond_state AS bondState,
            devices.rssi AS rssi,
            devices.alias AS alias,
            device_connection_records.id AS id,
            device_connection_records.timestamp AS timestamp,
            device_connection_records.connect_state AS connectState,
            device_connection_records.volume AS volume,
            device_connection_records.is_playing AS isPlaying,
            device_connection_records.battery_level AS batteryLevel,
            device_connection_records.headset_battery_level AS headsetBatteryLevel,
            device_connection_records.left_battery_level AS leftBatteryLevel,
            device_connection_records.right_battery_level AS rightBatteryLevel,
            device_connection_records.case_battery_level AS caseBatteryLevel,
            device_connection_records.left_earbud_role AS leftEarbudRole,
            device_connection_records.right_earbud_role AS rightEarbudRole,
            device_connection_records.event_type AS eventType,
            device_connection_records.phone_supported_codecs AS phoneSupportedCodecs,
            device_connection_records.negotiable_codecs AS negotiableCodecs,
            device_connection_records.active_codec AS activeCodec
        FROM devices
        INNER JOIN device_connection_records
            ON devices.mac = device_connection_records.device_mac
        WHERE devices.mac = :mac
        ORDER BY device_connection_records.timestamp DESC, device_connection_records.id DESC
        """
    )
    fun getRecordInfoListByMac(mac: String): Flow<List<RecordInfo>>

    @Query(
        """
        SELECT
            devices.mac AS mac,
            devices.name AS name,
            devices.device_type AS deviceType,
            devices.bluetooth_version AS bluetoothVersion,
            devices.uuids AS uuids,
            devices.bond_state AS bondState,
            devices.rssi AS rssi,
            devices.alias AS alias,
            device_connection_records.id AS id,
            device_connection_records.timestamp AS timestamp,
            device_connection_records.connect_state AS connectState,
            device_connection_records.volume AS volume,
            device_connection_records.is_playing AS isPlaying,
            device_connection_records.battery_level AS batteryLevel,
            device_connection_records.headset_battery_level AS headsetBatteryLevel,
            device_connection_records.left_battery_level AS leftBatteryLevel,
            device_connection_records.right_battery_level AS rightBatteryLevel,
            device_connection_records.case_battery_level AS caseBatteryLevel,
            device_connection_records.left_earbud_role AS leftEarbudRole,
            device_connection_records.right_earbud_role AS rightEarbudRole,
            device_connection_records.event_type AS eventType,
            device_connection_records.phone_supported_codecs AS phoneSupportedCodecs,
            device_connection_records.negotiable_codecs AS negotiableCodecs,
            device_connection_records.active_codec AS activeCodec
        FROM devices
        INNER JOIN device_connection_records
            ON devices.mac = device_connection_records.device_mac
        ORDER BY device_connection_records.timestamp DESC, device_connection_records.id DESC
        """
    )
    fun getRecordInfoListAll(): Flow<List<RecordInfo>>

    /**
     * 所有设备的耳机电量相关字段，按时间升序；用于多设备电量对比
     */
    @Query(
        """
        SELECT
            devices.mac AS mac,
            devices.name AS name,
            device_connection_records.id AS id,
            device_connection_records.timestamp AS timestamp,
            device_connection_records.event_type AS eventType,
            device_connection_records.headset_battery_level AS headsetBatteryLevel,
            device_connection_records.volume AS volume,
            device_connection_records.is_playing AS isPlaying
        FROM devices
        INNER JOIN device_connection_records
            ON devices.mac = device_connection_records.device_mac
        ORDER BY device_connection_records.timestamp ASC, device_connection_records.id ASC
        """
    )
    fun getBatteryRecordRows(): Flow<List<BatteryRecordRow>>

    @Query("DELETE FROM device_connection_records WHERE device_mac= :mac")
    suspend fun deleteRecordByDeviceMac(mac: String)
    @Query("DELETE FROM device_connection_records WHERE id= :id")
    suspend fun deleteRecordByDeviceId(id: Int)

    @Query("DELETE FROM device_connection_records")
    suspend fun deleteAll()
}
