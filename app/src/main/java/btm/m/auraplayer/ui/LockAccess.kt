// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import btm.m.auraplayer.LockScreenPlayerActivity
import btm.m.auraplayer.MainActivity
import btm.m.auraplayer.R
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.LockResult

internal const val LOCK_ENTRY_CHANNEL="player.lock.player67"
private const val LOCK_ENTRY_ID=670041

internal data class LockAccess(
    val overlay:Boolean, val notifications:Boolean, val channel:Boolean, val lockAllowed:Boolean,
    val restricted:Boolean, val exempt:Boolean,
) {
    val canNotify get()=notifications && channel && lockAllowed
    fun recommendation(temporaryEntry:Boolean,prior:LockResult):String?=when {
        !overlay && prior!=LockResult.VISIBLE -> "尚未允许悬浮窗。退到桌面后自动显示可能受限，点此检查本机设置。"
        temporaryEntry && !notifications -> "普通通知未允许。若自动显示受限，可点此开启临时入口通知。"
        temporaryEntry && (!channel || !lockAllowed) -> "临时入口的锁屏通知受限，点此查看通知类别。"
        restricted -> "系统限制了后台运行。播放容易中断时可点此检查。"
        else -> null
    }
    companion object {
        fun read(ctx:Context):LockAccess {
            val nm=ctx.getSystemService(NotificationManager::class.java)
            val channel=runCatching { nm?.getNotificationChannel(LOCK_ENTRY_CHANNEL) }.getOrNull()
            return LockAccess(
                FloatingLyricsBrandAdapter.canDrawOverlays(ctx),
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED &&
                    runCatching { nm?.areNotificationsEnabled() }.getOrNull()==true,
                channel?.importance!=NotificationManager.IMPORTANCE_NONE,
                channel?.lockscreenVisibility!=Notification.VISIBILITY_SECRET,
                runCatching { ctx.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted }.getOrNull()==true,
                FloatingLyricsBrandAdapter.isIgnoringBatteryOptimizations(ctx),
            )
        }
    }
}

/** An opt-in, quiet entry. No wakeup, full-screen intent, media metadata or notification trampoline. */
internal class LockEntryNotice(private val context:Context) {
    private val manager=context.getSystemService(NotificationManager::class.java)
    fun cancel() { runCatching { manager?.cancel(LOCK_ENTRY_ID) } }
    fun ensureChannel():Boolean {
        val nm=manager ?: return false
        return runCatching {
            if(nm.getNotificationChannel(LOCK_ENTRY_CHANNEL)==null) {
                nm.createNotificationChannel(NotificationChannel(LOCK_ENTRY_CHANNEL,"锁屏播放器入口",
                    NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description="仅在自动显示未确认时提供临时入口，不含歌名和歌词"
                    setShowBadge(false)
                    setSound(null,null)
                    enableVibration(false)
                })
            }
            true
        }.onFailure { AppJournal.activity("LOCK_PLAYER","channel_error=${it.javaClass.simpleName}") }.getOrDefault(false)
    }
    fun offer():Boolean {
        val nm=manager ?: return false
        if(!LockAccess.read(context).canNotify || !ensureChannel()) return false
        return runCatching {
            val target=Intent(context,LockScreenPlayerActivity::class.java)
                .setAction(MainActivity.ACTION_MEDIA_PLAYER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val tap=PendingIntent.getActivity(context,LOCK_ENTRY_ID,target,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notice=NotificationCompat.Builder(context,LOCK_ENTRY_CHANNEL)
                .setSmallIcon(R.drawable.ic_sonora_status)
                .setContentTitle("听川 · 锁屏播放器")
                .setContentText("轻触打开播放控制")
                .setContentIntent(tap).setAutoCancel(true).setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setLocalOnly(true)
                .setShowWhen(false).setSilent(true).setTimeoutAfter(45_000L).build()
            nm.notify(LOCK_ENTRY_ID,notice)
            true
        }.onFailure { AppJournal.activity("LOCK_PLAYER","notice_error=${it.javaClass.simpleName}") }.getOrDefault(false)
    }
}
