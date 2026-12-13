package com.safeloop.app

import android.Manifest
import android.annotation.SuppressLint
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
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/*
 * 블루투스 신호 주고받기. 사고를 감지한 폰은 호출 번호로 만든 이름(BleRange.serviceUuid)만 내보내고,
 * 가는 사람 폰은 그 이름만 골라 세기를 읽는다. 연결하지 않고, 사람·기기 정보를 주고받지 않으며, 서버로 보내지 않는다.
 */

private val blePermissions: Array<String> =
    if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE) else emptyArray()

internal fun bleGranted(context: Context) =
    blePermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

private fun adapter(context: Context) =
    (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.takeIf { it.isEnabled }

/** 사고를 감지한 폰이 내는 신호. 권한이 없거나 블루투스가 꺼져 있으면 조용히 건너뛴다(호출은 그대로 간다). */
@SuppressLint("MissingPermission")
object BleBeacon {
    private const val MAX_MS = 20 * 60_000L
    private var callback: AdvertiseCallback? = null
    private val handler = Handler(Looper.getMainLooper())

    fun start(context: Context, incidentId: String): Boolean {
        val app = context.applicationContext
        if (!bleGranted(app)) return false
        val advertiser = adapter(app)?.bluetoothLeAdvertiser ?: return false
        stop(app)
        val cb = object : AdvertiseCallback() {}
        return try {
            advertiser.startAdvertising(
                AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(false).setTimeout(0).build(),
                AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(BleRange.serviceUuid(incidentId))).build(),
                cb,
            )
            callback = cb
            handler.postDelayed({ stop(app) }, MAX_MS)
            true
        } catch (_: Exception) { false }
    }

    fun stop(context: Context) {
        handler.removeCallbacksAndMessages(null)
        val cb = callback ?: return
        callback = null
        try { adapter(context.applicationContext)?.bluetoothLeAdvertiser?.stopAdvertising(cb) } catch (_: Exception) {}
    }
}

/** 가는 사람 폰: 이 호출의 신호 세기를 읽어 거리 범위로 돌려준다. 신호가 없으면 null */
@SuppressLint("MissingPermission")
@Composable
fun rememberBleRange(callId: String): State<BleRange.Estimate?> {
    val context = LocalContext.current
    val state = remember(callId) { mutableStateOf<BleRange.Estimate?>(null) }
    val tracker = remember(callId) { BleTracker() }
    var granted by remember { mutableStateOf(bleGranted(context)) }
    if (!granted && LocalActivityResultRegistryOwner.current != null) {
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = bleGranted(context) }
        LaunchedEffect(Unit) { ask.launch(blePermissions) }
    }
    DisposableEffect(callId, granted) {
        val scanner = if (granted) adapter(context)?.bluetoothLeScanner else null
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val now = SystemClock.elapsedRealtime()
                tracker.push(result.rssi, now)
                state.value = tracker.current(now)
            }
        }
        try {
            scanner?.startScan(
                listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(BleRange.serviceUuid(callId))).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                cb,
            )
        } catch (_: Exception) {}
        onDispose { try { scanner?.stopScan(cb) } catch (_: Exception) {} }
    }
    // 신호가 끊기면 지운다.
    LaunchedEffect(callId) { while (true) { delay(2_000); state.value = tracker.current(SystemClock.elapsedRealtime()) } }
    return state
}
