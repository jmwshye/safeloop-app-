package com.safeloop.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat

/** 블루투스 저전력 신호 내기·듣기. 권한과 블루투스 상태를 먼저 보고, 안 되면 false를 돌려준다. 감시와 호출은 블루투스 없이도 그대로 동작한다. */
object BleRadio {
    /** 안전고리 신호를 알아보는 서비스 UUID. 신호 내용은 이 UUID의 서비스 데이터 4바이트(근무별 임시 번호)뿐이다. */
    val SERVICE: ParcelUuid = ParcelUuid.fromString("5afe1007-3c2b-4e8a-9b6d-0e4c7a91d2f5")

    enum class Status(val label: String) {
        NO_HARDWARE("이 폰은 블루투스 저전력을 지원하지 않아요"),
        NO_PERMISSION("근처 기기·위치 권한이 필요해요"),
        OFF("블루투스가 꺼져 있어요"),
        READY("켜져 있어요"),
    }

    /** 위치로 쓰는 값이라 Android 12 이상에서도 위치 권한을 함께 받는다(neverForLocation을 붙이지 않음). */
    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.ACCESS_FINE_LOCATION)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun status(context: Context): Status {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return Status.NO_HARDWARE
        val adapter = adapter(context) ?: return Status.NO_HARDWARE
        if (permissions().any { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }) return Status.NO_PERMISSION
        return if (runCatching { adapter.isEnabled }.getOrDefault(false)) Status.READY else Status.OFF
    }

    internal fun adapter(context: Context): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
}

/**
 * 근무 중 신호 내기. 저전력 간격(약 1초), 연결 불가, 기기 이름 없음(폰 이름에 본명이 들어 있는 경우가 많다).
 * 송신 세기는 높음. 12/3 실측에서 중간(-7dBm)은 바로 옆 노트북에서도 -71dBm으로 약했다. 배터리는 간격이 좌우한다.
 */
class BleAdvertiser(context: Context) {
    private val app = context.applicationContext
    private var callback: AdvertiseCallback? = null
    val running get() = callback != null

    @SuppressLint("MissingPermission") // status()에서 권한을 확인한다.
    fun start(token: String, onFail: (Int) -> Unit = {}): Boolean {
        stop()
        val bytes = BleToken.bytes(token) ?: return false
        if (BleRadio.status(app) != BleRadio.Status.READY) return false
        val advertiser = BleRadio.adapter(app)?.bluetoothLeAdvertiser ?: return false
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(false).setTimeout(0).build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false).addServiceData(BleRadio.SERVICE, bytes).build()
        val cb = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) { if (callback === this) callback = null; onFail(errorCode) }
        }
        return try { callback = cb; advertiser.startAdvertising(settings, data, cb); true }
        catch (_: SecurityException) { callback = null; false }
        catch (_: IllegalStateException) { callback = null; false }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        val cb = callback ?: return
        callback = null
        runCatching { BleRadio.adapter(app)?.bluetoothLeAdvertiser?.stopAdvertising(cb) }
    }
}

/**
 * 안전고리 신호 듣기. 서비스 데이터로 거른 스캔이라 화면이 꺼진 감시 서비스에서도 결과가 온다.
 * 안드로이드는 30초 안에 스캔을 다섯 번 넘게 시작하면 조용히 막으므로 자주 껐다 켜지 않는다.
 */
class BleScanner(context: Context) {
    private val app = context.applicationContext
    private var callback: ScanCallback? = null
    val running get() = callback != null

    /** onSeen(번호, 세기 dBm, 들린 시각 epoch 밀리초). 콜백은 메인 스레드에서 온다. */
    @SuppressLint("MissingPermission")
    fun start(lowLatency: Boolean, onSeen: (String, Int, Long) -> Unit, onFail: (Int) -> Unit = {}): Boolean {
        stop()
        if (BleRadio.status(app) != BleRadio.Status.READY) return false
        val scanner = BleRadio.adapter(app)?.bluetoothLeScanner ?: return false
        // 데이터 마스크를 0으로 두어 UUID만 맞으면 번호와 상관없이 받는다.
        val filter = ScanFilter.Builder().setServiceData(BleRadio.SERVICE, ByteArray(BleToken.BYTES), ByteArray(BleToken.BYTES)).build()
        val settings = ScanSettings.Builder().setScanMode(if (lowLatency) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).setReportDelay(0).build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = seen(result)
            override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::seen)
            override fun onScanFailed(errorCode: Int) { if (callback === this) callback = null; onFail(errorCode) }
            private fun seen(result: ScanResult) {
                val token = BleToken.fromServiceData(result.scanRecord?.getServiceData(BleRadio.SERVICE)) ?: return
                val at = System.currentTimeMillis() - SystemClock.elapsedRealtime() + result.timestampNanos / 1_000_000
                onSeen(token, result.rssi, at)
            }
        }
        return try { callback = cb; scanner.startScan(listOf(filter), settings, cb); true }
        catch (_: SecurityException) { callback = null; false }
        catch (_: IllegalStateException) { callback = null; false }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        val cb = callback ?: return
        callback = null
        runCatching { BleRadio.adapter(app)?.bluetoothLeScanner?.stopScan(cb) }
    }
}
