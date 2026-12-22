package com.tjlabs.tjlabscommon_sdk_android.rfd

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import com.tjlabs.tjlabscommon_sdk_android.PermissionReason
import com.tjlabs.tjlabscommon_sdk_android.RfdError

/** 스캔 가능 조건 (core platform/permissions.md §2, platform.md "PermissionReason"). 처음 걸린 이유를 돌려준다. */
internal object BlePermissions {
    fun check(context: Context): RfdError? {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            return RfdError.BluetoothUnsupported
        }
        permissionReason(context)?.let { return RfdError.PermissionDenied(it) }
        if (!adapter.isEnabled) return RfdError.BluetoothOff
        return null
    }

    fun permissionReason(context: Context): PermissionReason? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!granted(context, Manifest.permission.BLUETOOTH_SCAN)) return PermissionReason.MISSING_SCAN_PERMISSION
            if (hasNeverForLocation(context)) return PermissionReason.NEVER_FOR_LOCATION
        } else {
            if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return PermissionReason.MISSING_LOCATION_PERMISSION
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val locationOn = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm?.isLocationEnabled ?: true
                else lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true || lm?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
            }.getOrDefault(true)
            if (!locationOn) return PermissionReason.LOCATION_SERVICE_OFF
        }
        return null
    }

    private fun granted(context: Context, p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun hasNeverForLocation(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return runCatching {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            val perms = info.requestedPermissions ?: return false
            val flags = info.requestedPermissionsFlags ?: return false
            val i = perms.indexOf(Manifest.permission.BLUETOOTH_SCAN)
            i >= 0 && (flags[i] and PackageInfo.REQUESTED_PERMISSION_NEVER_FOR_LOCATION) != 0
        }.getOrDefault(false)
    }
}
