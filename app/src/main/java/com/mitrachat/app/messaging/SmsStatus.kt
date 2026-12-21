package com.mitrachat.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import android.telephony.SmsManager

internal fun markOutgoingMessage(context: Context, messageUri: Uri?) {
    val id = messageUri?.lastPathSegment ?: return
    context.getSharedPreferences("outgoing_sms", Context.MODE_PRIVATE)
        .edit().putBoolean(id, true).apply()
}

internal fun isOutgoingMessage(context: Context, sms: SmsItem): Boolean {
    return sms.type == Telephony.Sms.MESSAGE_TYPE_SENT ||
        sms.type == Telephony.Sms.MESSAGE_TYPE_QUEUED ||
        sms.type == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
        context.getSharedPreferences("outgoing_sms", Context.MODE_PRIVATE)
            .getBoolean(sms.id.toString(), false)
}

internal fun sendSmsWithStatus(context: Context, number: String, message: String, messageUri: Uri?) {
    val sentIntent = Intent(context, SmsSentReceiver::class.java).apply {
        action = "com.mitrachat.app.SMS_SENT"
        data = messageUri
    }
    val requestCode = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
    val sentPendingIntent = PendingIntent.getBroadcast(context, requestCode, sentIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val deliveryIntent = Intent(context, SmsDeliveryReceiver::class.java).apply {
        action = "com.mitrachat.app.SMS_DELIVERED"
        data = messageUri
    }
    val deliveryPendingIntent = PendingIntent.getBroadcast(context, requestCode + 1, deliveryIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    SmsManager.getDefault().sendTextMessage(number, null, message, sentPendingIntent, deliveryPendingIntent)
}

class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val messageUri = intent.data ?: return
        val newType = if (resultCode == android.app.Activity.RESULT_OK) {
            Telephony.Sms.MESSAGE_TYPE_SENT
        } else {
            Telephony.Sms.MESSAGE_TYPE_FAILED
        }
        val values = ContentValues().apply { put(Telephony.Sms.TYPE, newType) }
        context.contentResolver.update(messageUri, values, null, null)
    }
}

class SmsDeliveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data?.toString() ?: return
        val delivered = resultCode == android.app.Activity.RESULT_OK
        context.getSharedPreferences("sms_delivery", Context.MODE_PRIVATE).edit().putBoolean(uri, delivered).apply()
        context.sendBroadcast(Intent("com.mitrachat.app.DELIVERY_STATUS_CHANGED").setPackage(context.packageName))
    }
}
