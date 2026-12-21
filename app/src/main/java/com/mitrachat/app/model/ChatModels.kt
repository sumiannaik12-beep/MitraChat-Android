package com.mitrachat.app

internal data class SmsItem(
    val id: Long,
    val address: String,
    val body: String,
    val date: Long,
    val receivedDate: Long,
    val sentDate: Long,
    val type: Int,
    val read: Boolean
)

internal data class ContactItem(val name: String, val number: String)

internal data class InternetConversationItem(
    val id: String,
    val peerUid: String,
    val peerName: String,
    val lastMessage: String,
    val lastMessageAt: Long
)

internal data class InternetMessageItem(
    val id: String,
    val senderUid: String,
    val text: String,
    val sentAt: Long
)

internal data class ChatListRow(
    val key: String,
    val timestamp: Long,
    val sms: SmsItem? = null,
    val internet: InternetConversationItem? = null
)
