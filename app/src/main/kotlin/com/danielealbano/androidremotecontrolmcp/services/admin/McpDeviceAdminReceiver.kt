package com.danielealbano.androidremotecontrolmcp.services.admin

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Optional Device Admin receiver providing hard `lockNow()` and uninstall protection.
 * Activated manually by the user in Android Settings > Security > Device admin apps.
 */
class McpDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(
        context: Context,
        intent: Intent,
    ) {
        Log.i(TAG, "Device admin enabled")
    }

    override fun onDisabled(
        context: Context,
        intent: Intent,
    ) {
        Log.i(TAG, "Device admin disabled")
    }

    companion object {
        private const val TAG = "McpDeviceAdmin"
    }
}
