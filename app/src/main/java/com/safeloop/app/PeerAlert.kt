package com.safeloop.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * 동료 긴급 호출 알림. 푸시(PushService)와 폴링(WorkerController)이 같은 알림을 쓴다.
 * 푸시가 오지 않아도 폴링으로 새 호출을 받으면 소리·진동·알림으로 알린다(U3).
 */
object PeerAlert {
    private const val SEEN = "peerAlerted"
    private fun prefs(context: Context) = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)

    /** 이 호출을 처음 알리면 기록하고 true. 푸시로 이미 알린 호출을 폴링이 다시 울리지 않게 한다. */
    fun firstTime(context: Context, incidentId: String): Boolean = synchronized(this) {
        val next = rememberAlerted(prefs(context).getString(SEEN, null), incidentId) ?: return false
        prefs(context).edit().putString(SEEN, next).apply()
        true
    }

    /** 알린 호출이 더 이상 내 응답을 기다리지 않으면(다른 동료 수락·종료·거절) 알림을 지운다. 푸시가 없으면 종료 알림도 오지 않는다. */
    fun clearAnswered(context: Context, stillIncoming: Set<String>) {
        val nm = context.getSystemService(NotificationManager::class.java)
        staleAlerts(prefs(context).getString(SEEN, null), stillIncoming).forEach { nm.cancel(it.hashCode()) }
    }

    /** 긴급 호출 알림을 띄우고 울린다. 알림 번호는 사건마다 하나라 푸시와 폴링이 겹쳐도 알림은 하나다. */
    fun show(context: Context, site: String, incident: String, recipientId: String?, eventId: String? = null, type: String = "incident_alert", entityId: String? = null) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("alerts", "안전 확인 요청", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        val id = incident.hashCode()
        val intent = Intent(context, MainActivity::class.java).putExtra("siteId", site).putExtra("callId", incident)
            .putExtra("eventId", eventId).putExtra("recipientId", recipientId).putExtra("notificationType", type).putExtra("entityId", entityId)
            .putExtra("peerAlert", true)
        val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dial = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java)
            .setAction("com.safeloop.app.DIAL_119").putExtra("dial119", true).putExtra("recipientId", recipientId).putExtra("siteId", site).putExtra("callId", incident),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, "alerts")
            .setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("동료 안전 확인 요청")
            .setContentText("본인의 안전을 확보한 뒤 앱에서 동료의 상태를 확인해 주세요.")
            .setContentIntent(open).setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
            .addAction(0, "현장 확인", open).addAction(0, "119 전화 화면", dial).setFullScreenIntent(open, true).setCategory(NotificationCompat.CATEGORY_ALARM)
        SafetyAlarm.start(context, 10_000, SafetySpeech.PEER_ALERT)
        runCatching { nm.notify(id, notification.build()) }
    }
}

/** 알린 호출 목록(최근 keep개)에 id를 더한 값. 이미 있으면 null. */
internal fun rememberAlerted(saved: String?, id: String, keep: Int = 30): String? {
    val ids = saved?.split(',')?.filter { it.isNotBlank() }.orEmpty()
    if (id in ids) return null
    return (ids + id).takeLast(keep).joinToString(",")
}

/** 알린 호출 가운데 이제 내 응답을 기다리지 않는 것. */
internal fun staleAlerts(saved: String?, stillIncoming: Set<String>): List<String> =
    saved?.split(',')?.filter { it.isNotBlank() && it !in stillIncoming }.orEmpty()

/** 내가 초대받았고 아직 아무도 수락하지 않은 호출(3-4). 거절했거나 다른 동료가 수락하면 울리지 않는다. */
internal fun callsToAlert(calls: List<WorkerCall>, uid: String): List<WorkerCall> =
    calls.filter { it.stageFor(uid) == CallStage.INCOMING && it.recipients.any { r -> r.id == uid && r.declinedAt == null } }
