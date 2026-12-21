package com.antigravity.unihome.ui.components

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.util.Log
import android.widget.Toast
import com.antigravity.unihome.model.Ecosystem

object NativeAppLauncher {
    private const val TAG = "UniHomeLauncher"

    fun openEcosystemApp(context: Context, ecosystem: Ecosystem) {
        val pkg = ecosystem.packageName
        if (pkg.isBlank()) {
            Toast.makeText(context, "Локальное ONVIF/RTSP устройство", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } else {
            Toast.makeText(context, "Приложение ${ecosystem.displayName} не установлено", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Attempts to launch the native ecosystem app in a floating/freeform window (via public
     * ActivityOptions.setLaunchBounds) or adjacent split-screen when already in multi-window mode.
     */
    fun openEcosystemAppAdjacent(context: Context, ecosystem: Ecosystem) {
        val pkg = ecosystem.packageName
        if (pkg.isBlank()) return
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Toast.makeText(context, "Приложение ${ecosystem.displayName} не установлено", Toast.LENGTH_SHORT).show()
            return
        }

        val activity = context as? Activity
        val inMultiWindow = activity?.isInMultiWindowMode == true

        if (inMultiWindow) {
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            )
            runCatching { context.startActivity(intent) }
                .onFailure {
                    Log.w(TAG, "Adjacent launch failed: ${it.message}")
                    openEcosystemApp(context, ecosystem)
                }
            return
        }

        // Fullscreen -> request a centered floating freeform window using public Android API
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val marginX = (w * 0.08f).toInt()
        val topY = (h * 0.14f).toInt()
        val bottomY = (h * 0.72f).toInt()
        val bounds = Rect(marginX, topY, w - marginX, bottomY)

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val options = ActivityOptions.makeBasic().apply {
            setLaunchBounds(bounds)
        }

        runCatching {
            context.startActivity(intent, options.toBundle())
        }.onFailure { err ->
            Log.w(TAG, "Freeform launch failed (${err.message}), falling back to normal launch")
            openEcosystemApp(context, ecosystem)
        }
    }
}
