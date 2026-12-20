package com.mitrachat.app

import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.os.Build
import android.os.Bundle
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.border
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FieldValue

private val Ink = Color(0xFF202124)
private val Muted = Color(0xFF687078)
private val Brand = Color(0xFF176B87)
private val Canvas = Color(0xFFF4F7FF)
private val GlassBorder = Color.White.copy(alpha = 0.88f)
private val GlassSurface = Color.White.copy(alpha = 0.46f)
private val GlassBlue = Color(0xFFB9DDF7).copy(alpha = 0.54f)

private data class SmsItem(
    val id: Long,
    val address: String,
    val body: String,
    val date: Long,
    val type: Int,
    val read: Boolean
)

private data class ContactItem(val name: String, val number: String)

private data class InternetConversationItem(
    val id: String,
    val peerUid: String,
    val peerName: String,
    val lastMessage: String,
    val lastMessageAt: Long
)

private data class InternetMessageItem(
    val id: String,
    val senderUid: String,
    val text: String,
    val sentAt: Long
)

private data class ChatListRow(
    val key: String,
    val timestamp: Long,
    val sms: SmsItem? = null,
    val internet: InternetConversationItem? = null
)

private fun markOutgoingMessage(context: Context, messageUri: Uri?) {
    val id = messageUri?.lastPathSegment ?: return
    context.getSharedPreferences("outgoing_sms", Context.MODE_PRIVATE)
        .edit().putBoolean(id, true).apply()
}

private fun isOutgoingMessage(context: Context, sms: SmsItem): Boolean {
    return sms.type == Telephony.Sms.MESSAGE_TYPE_SENT ||
        sms.type == Telephony.Sms.MESSAGE_TYPE_QUEUED ||
        sms.type == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
        context.getSharedPreferences("outgoing_sms", Context.MODE_PRIVATE)
            .getBoolean(sms.id.toString(), false)
}

private fun sendSmsWithStatus(context: Context, number: String, message: String, messageUri: Uri?) {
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

class MainActivity : ComponentActivity() {
    var resumeTick by mutableIntStateOf(0)
        private set
    var deliveryTick by mutableIntStateOf(0)
        private set
    private val deliveryStatusListener = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { deliveryTick++ }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val filter = android.content.IntentFilter("com.mitrachat.app.DELIVERY_STATUS_CHANGED")
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(deliveryStatusListener, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(deliveryStatusListener, filter)
        }
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Brand,
                background = Canvas,
                surface = Color.White
            )) {
                MitraChatHome(this)
            }
        }
    }

    override fun onDestroy() {
        unregisterReceiver(deliveryStatusListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }


}

private fun isDefaultSmsApp(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        roleManager?.isRoleHeld(RoleManager.ROLE_SMS) == true
    } else {
        Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
    }
}

private fun smsRoleDiagnostic(context: Context): String {
    val defaultPackage = Telephony.Sms.getDefaultSmsPackage(context) ?: "none"
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        "SMS role held: ${roleManager?.isRoleHeld(RoleManager.ROLE_SMS)} • Default package: $defaultPackage"
    } else {
        "Default SMS package: $defaultPackage"
    }
}

private fun loadContactNames(context: Context, numbers: Set<String>): Map<String, String> {
    if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return emptyMap()
    val names = mutableMapOf<String, String>()
    for (number in numbers) {
        try {
            val lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            context.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrBlank()) names[number] = name
                }
            }
        } catch (_: Exception) {
            // Keep showing the phone number if a contact cannot be resolved.
        }
    }
    return names
}

private fun loadAllContacts(context: Context): List<ContactItem> {
    if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return emptyList()
    val contacts = linkedMapOf<String, ContactItem>()
    val projection = arrayOf(
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
        ContactsContract.CommonDataKinds.Phone.NUMBER
    )
    context.contentResolver.query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        projection,
        null,
        null,
        "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC"
    )?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        while (cursor.moveToNext()) {
            val name = if (nameIndex >= 0) cursor.getString(nameIndex).orEmpty() else ""
            val number = if (numberIndex >= 0) cursor.getString(numberIndex).orEmpty() else ""
            if (name.isNotBlank() && number.isNotBlank()) {
                contacts.putIfAbsent(number, ContactItem(name, number))
            }
        }
    }
    return contacts.values.toList()
}

private fun loadSms(context: Context): List<SmsItem> {
    if (!isDefaultSmsApp(context)) return emptyList()
    val result = mutableListOf<SmsItem>()
    val projection = arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ)
    context.contentResolver.query(
        Telephony.Sms.CONTENT_URI,
        projection,
        null,
        null,
        "${Telephony.Sms.DATE} DESC"
    )?.use { cursor ->
        val idIndex = cursor.getColumnIndex(Telephony.Sms._ID)
        val addressIndex = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
        val bodyIndex = cursor.getColumnIndex(Telephony.Sms.BODY)
        val dateIndex = cursor.getColumnIndex(Telephony.Sms.DATE)
        val typeIndex = cursor.getColumnIndex(Telephony.Sms.TYPE)
        val readIndex = cursor.getColumnIndex(Telephony.Sms.READ)
        while (cursor.moveToNext()) {
            result.add(
                SmsItem(
                    id = if (idIndex >= 0) cursor.getLong(idIndex) else -1L,
                    address = if (addressIndex >= 0) cursor.getString(addressIndex).orEmpty() else "Unknown",
                    body = if (bodyIndex >= 0) cursor.getString(bodyIndex).orEmpty() else "",
                    date = if (dateIndex >= 0) cursor.getLong(dateIndex) else 0L,
                    type = if (typeIndex >= 0) cursor.getInt(typeIndex) else Telephony.Sms.MESSAGE_TYPE_INBOX,
                    read = readIndex < 0 || cursor.getInt(readIndex) == 1
                )
            )
        }
    }
    return result
}

@Composable
private fun MitraChatHome(activity: MainActivity) {
    var search by remember { mutableStateOf("") }
    var showUnreadOnly by remember { mutableStateOf(false) }
    var showContacts by remember { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    var darkGlass by remember { mutableStateOf(activity.getSharedPreferences("mitra_settings", Context.MODE_PRIVATE).getBoolean("dark_glass", false)) }
    var showSettings by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf("Chats") }
    var chatCategory by remember { mutableStateOf("Internet") }
    var showDefaultPrompt by remember { mutableStateOf(!isDefaultSmsApp(activity)) }
    var allContacts by remember { mutableStateOf(emptyList<ContactItem>()) }
    var selectedAddress by remember { mutableStateOf<String?>(null) }
    var selectedInternetConversationId by remember { mutableStateOf<String?>(null) }
    var selectedInternetPeerName by remember { mutableStateOf("") }
    var internetConversations by remember { mutableStateOf(emptyList<InternetConversationItem>()) }
    var internetMessages by remember { mutableStateOf(emptyList<InternetMessageItem>()) }
    var replyText by remember { mutableStateOf("") }
    var replyStatus by remember { mutableStateOf("") }
    var isDefault by remember { mutableStateOf(isDefaultSmsApp(activity)) }
    val resumeTick = activity.resumeTick
    val deliveryTick = activity.deliveryTick
    var smsItems by remember { mutableStateOf(emptyList<SmsItem>()) }
    var contactNames by remember { mutableStateOf(emptyMap<String, String>()) }
    var inboxStatus by remember { mutableStateOf("Checking SMS access...") }
    var permissionRefresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val signedInUid = FirebaseAuth.getInstance().currentUser?.uid
    DisposableEffect(signedInUid) {
        if (signedInUid == null) {
            internetConversations = emptyList()
            onDispose { }
        } else {
            val registration = FirebaseFirestore.getInstance().collection("conversations")
                .whereArrayContains("participants", signedInUid)
                .addSnapshotListener { snapshot, error ->
                    if (error == null && snapshot != null) {
                        internetConversations = snapshot.documents.mapNotNull { doc ->
                            val participants = doc.get("participants") as? List<*> ?: return@mapNotNull null
                            val peerUid = participants.filterIsInstance<String>().firstOrNull { it != signedInUid } ?: return@mapNotNull null
                            val names = doc.get("participantNames") as? Map<*, *>
                            InternetConversationItem(
                                id = doc.id,
                                peerUid = peerUid,
                                peerName = names?.get(peerUid) as? String ?: "MitraChat contact",
                                lastMessage = doc.getString("lastMessage").orEmpty(),
                                lastMessageAt = doc.getTimestamp("lastMessageAt")?.toDate()?.time ?: 0L
                            )
                        }.sortedByDescending { it.lastMessageAt }
                    }
                }
            onDispose { registration.remove() }
        }
    }

    DisposableEffect(selectedInternetConversationId) {
        val conversationId = selectedInternetConversationId
        if (conversationId == null || signedInUid == null) {
            internetMessages = emptyList()
            onDispose { }
        } else {
            val registration = FirebaseFirestore.getInstance().collection("conversations")
                .document(conversationId).collection("messages")
                .orderBy("createdAt")
                .addSnapshotListener { snapshot, error ->
                    if (error == null && snapshot != null) {
                        internetMessages = snapshot.documents.map { doc ->
                            InternetMessageItem(
                                id = doc.id,
                                senderUid = doc.getString("senderId").orEmpty(),
                                text = doc.getString("text").orEmpty(),
                                sentAt = doc.getTimestamp("createdAt")?.toDate()?.time ?: System.currentTimeMillis()
                            )
                        }
                    }
                }
            onDispose { registration.remove() }
        }
    }


    val requiredSmsPermissions = arrayOf(
        android.Manifest.permission.READ_SMS,
        android.Manifest.permission.SEND_SMS,
        android.Manifest.permission.RECEIVE_SMS
    )
    val smsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val denied = results.filterValues { granted -> !granted }.keys
        inboxStatus = if (denied.isEmpty()) {
            "SMS permissions granted. Loading inbox..."
        } else {
            "Permission denied: ${denied.joinToString { it.substringAfterLast(".") }}. Allow them in App settings."
        }
        permissionRefresh++
    }
    val contactsGranted = activity.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED
    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionRefresh++
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(contactsGranted, permissionRefresh) {
        allContacts = if (contactsGranted) withContext(Dispatchers.IO) { loadAllContacts(activity) } else emptyList()
    }

    LaunchedEffect(smsItems, contactsGranted, permissionRefresh) {
        contactNames = if (contactsGranted) {
            withContext(Dispatchers.IO) { loadContactNames(activity, smsItems.map { it.address }.toSet()) }
        } else {
            emptyMap()
        }
    }

    val hasSmsPermissions = requiredSmsPermissions.all { permission ->
        activity.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(resumeTick) {
        isDefault = isDefaultSmsApp(activity)
        if (!isDefault) showDefaultPrompt = true
        inboxStatus = smsRoleDiagnostic(activity)
        permissionRefresh++
    }

    LaunchedEffect(isDefault) {
        if (isDefault && !hasSmsPermissions) {
            smsPermissionLauncher.launch(requiredSmsPermissions)
        }
    }

    LaunchedEffect(isDefault, permissionRefresh) {
        if (!isDefault) {
            smsItems = emptyList()
            inboxStatus = "MitraChat is not the active default SMS app."
        } else if (!hasSmsPermissions) {
            smsItems = emptyList()
            inboxStatus = "SMS permissions are needed. Tap Grant SMS permissions."
        } else {
            try {
                val loaded = withContext(Dispatchers.IO) { loadSms(activity) }
                smsItems = loaded
                inboxStatus = "SMS access OK • ${loaded.size} messages found"
            } catch (error: Exception) {
                smsItems = emptyList()
                inboxStatus = "Could not read SMS: ${error.javaClass.simpleName}: ${error.message ?: "unknown error"}"
            }
        }
    }
    var showInternetAuth by remember { mutableStateOf(false) }
    var internetRegisterMode by remember { mutableStateOf(true) }
    var internetName by remember { mutableStateOf("") }
    var internetPhone by remember { mutableStateOf("") }
    var internetPassword by remember { mutableStateOf("") }
    var internetConfirmPassword by remember { mutableStateOf("") }
    var internetAuthStatus by remember { mutableStateOf("") }
    var internetAuthBusy by remember { mutableStateOf(false) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var inviteCode by remember { mutableStateOf("") }
    var inviteInput by remember { mutableStateOf("") }
    var inviteStatus by remember { mutableStateOf("") }
    var inviteBusy by remember { mutableStateOf(false) }
    var showCompose by remember { mutableStateOf(false) }
    var phoneNumber by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }

    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        isDefault = isDefaultSmsApp(activity)
        inboxStatus = smsRoleDiagnostic(activity)
        permissionRefresh++
    }

    fun requestSmsRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = activity.getSystemService(RoleManager::class.java)
            if (roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                roleLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS))
            }
        } else {
            @Suppress("DEPRECATION")
            roleLauncher.launch(Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).putExtra(
                Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, activity.packageName
            ))
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.linearGradient(
                    colors = if (darkGlass) listOf(Color(0xFF080D18), Color(0xFF111A2B), Color(0xFF101522)) else listOf(Color(0xFFEAF3FF), Color(0xFFF7F1FF), Color(0xFFE8F7F7))
                )
            )
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 18.dp, bottom = 12.dp)
                        .background(
                            Brush.linearGradient(if (darkGlass) listOf(Color(0xFF26364F).copy(alpha = 0.82f), Color(0xFF18243A).copy(alpha = 0.70f), Color(0xFF344968).copy(alpha = 0.52f)) else listOf(Color.White.copy(alpha = 0.78f), Color(0xFFE3EEFF).copy(alpha = 0.38f), Color.White.copy(alpha = 0.58f))),
                            RoundedCornerShape(28.dp)
                        )
                        .border(1.dp, GlassBorder, RoundedCornerShape(28.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectedInternetConversationId != null) {
                        Text("‹", color = Ink, fontSize = 34.sp, modifier = Modifier.clickable { selectedInternetConversationId = null; selectedInternetPeerName = ""; replyText = "" }.padding(end = 8.dp))
                        Box(
                            modifier = Modifier.size(44.dp).background(Brush.linearGradient(listOf(Color(0xFFD7E9FF), Color(0xFFEADFFF))), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(selectedInternetPeerName.take(1).uppercase(), color = Brand, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(selectedInternetPeerName, color = if (darkGlass) Color(0xFFF3F6FF) else Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Text("MitraChat • Internet  ✓ Connected", color = Color(0xFF2386D8), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    } else if (selectedAddress != null) {
                        Text("‹", color = Ink, fontSize = 34.sp, modifier = Modifier.clickable { selectedAddress = null; replyText = ""; showContacts = false }.padding(end = 8.dp))
                        Box(
                            modifier = Modifier.size(44.dp).background(Brush.linearGradient(listOf(Color(0xFFD7E9FF), Color(0xFFEADFFF))), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text((contactNames[selectedAddress] ?: selectedAddress.orEmpty()).take(1).uppercase(), color = Brand, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(contactNames[selectedAddress] ?: selectedAddress.orEmpty(), color = if (darkGlass) Color(0xFFF3F6FF) else Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Text("SMS • ${selectedAddress.orEmpty()}", color = if (darkGlass) Color(0xFFB7C4D9) else Muted, fontSize = 12.sp)
                        }
                    } else {
                        if (showContacts) {
                            Text("‹", color = Ink, fontSize = 34.sp, modifier = Modifier.clickable { showContacts = false; search = "" }.padding(end = 12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (showSettings) "Settings" else if (showContacts || selectedTab == "Contacts") "Contacts" else "MitraChat", color = if (darkGlass) Color(0xFFF3F6FF) else Ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                            if (showSettings || showContacts || selectedTab == "Contacts" || FirebaseAuth.getInstance().currentUser == null) {
                                Text(if (showSettings) "Your preferences" else if (showContacts || selectedTab == "Contacts") "${allContacts.size} saved contacts" else "Your conversations, all in one place", color = if (darkGlass) Color(0xFFB7C4D9) else Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }

                if (isDefault && !contactsGranted) {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        colors = CardDefaults.cardColors(containerColor = if (darkGlass) Color(0xFF202D42) else Color(0xFFE7F0F5))
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Show saved contact names", fontWeight = FontWeight.SemiBold, color = if (darkGlass) Color(0xFFF3F6FF) else Ink)
                            Spacer(Modifier.height(6.dp))
                            Text("Allow Contacts access so MitraChat can show names instead of phone numbers. SMS will still work if you skip this.", color = Muted, fontSize = 13.sp)
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { contactsPermissionLauncher.launch(android.Manifest.permission.READ_CONTACTS) }) {
                                Text("Allow Contacts")
                            }
                        }
                    }
                }

                if (isDefault && !hasSmsPermissions) {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFE7F0F5))
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("MitraChat needs SMS permissions", fontWeight = FontWeight.SemiBold, color = Ink)
                            Spacer(Modifier.height(6.dp))
                            Text("Allow SMS access to read your inbox, receive messages and send SMS using your SIM.", color = Muted, fontSize = 13.sp)
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { smsPermissionLauncher.launch(requiredSmsPermissions) }) {
                                Text("Grant SMS permissions")
                            }
                        }
                    }
                }

                if (selectedAddress == null && selectedInternetConversationId == null && selectedTab != "Chats" && !showSettings) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        TextField(
                            value = search,
                            onValueChange = { search = it },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            singleLine = true,
                            placeholder = { Text(if (showContacts) "Search contacts" else "Search messages or numbers") },
                            leadingIcon = { Text("⌕", fontSize = 23.sp, color = Muted) },
                            shape = RoundedCornerShape(28.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = if (darkGlass) Color(0xFF26364F).copy(alpha = 0.88f) else Color.White.copy(alpha = 0.64f),
                                unfocusedContainerColor = if (darkGlass) Color(0xFF1B2940).copy(alpha = 0.78f) else Color.White.copy(alpha = 0.48f),
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(
                                selected = !showUnreadOnly,
                                onClick = { showUnreadOnly = false },
                                label = { Text("All") }
                            )
                            Spacer(Modifier.width(8.dp))
                            FilterChip(
                                selected = showUnreadOnly,
                                onClick = { showUnreadOnly = true },
                                label = { Text("Unread") }
                            )
                        }
                    }
                }

                if (selectedAddress == null && selectedInternetConversationId == null && selectedTab == "Chats" && !showSettings) {
                    val accountSignedIn = FirebaseAuth.getInstance().currentUser != null
                    Column(Modifier.fillMaxSize()) {
                        if (!accountSignedIn) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("All conversations", color = if (darkGlass) Color(0xFFF3F6FF) else Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text("Internet not signed in", color = Muted, fontSize = 11.sp)
                            }
                            Text(
                                "SMS aur Internet chats ek hi list mein. Internet messaging setup agle step mein connect hogi.",
                                color = if (darkGlass) Color(0xFFB7C4D9) else Muted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                            )
                        }
                        val visibleItems = remember(smsItems, showUnreadOnly, search, contactNames) {
                            smsItems
                                .asSequence()
                                .filter { (!showUnreadOnly || (it.type == Telephony.Sms.MESSAGE_TYPE_INBOX && !it.read)) &&
                                    (it.address.contains(search, ignoreCase = true) || it.body.contains(search, ignoreCase = true) ||
                                        (contactNames[it.address]?.contains(search, ignoreCase = true) == true)) }
                                .groupBy { it.address }
                                .values
                                .mapNotNull { thread -> thread.maxByOrNull { it.date } }
                                .sortedByDescending { it.date }
                        }

                        val visibleInternetItems = remember(internetConversations, showUnreadOnly, search) {
                            if (showUnreadOnly) emptyList() else internetConversations.filter {
                                it.peerName.contains(search, ignoreCase = true) ||
                                    it.lastMessage.contains(search, ignoreCase = true) || search.isBlank()
                            }
                        }
                        val combinedChatRows = remember(visibleItems, visibleInternetItems) {
                            (visibleItems.map { ChatListRow("sms_" + it.address, it.date, sms = it) } +
                                visibleInternetItems.map { ChatListRow("internet_" + it.id, it.lastMessageAt, internet = it) })
                                .sortedByDescending { it.timestamp }
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(selected = !showUnreadOnly, onClick = { showUnreadOnly = false }, label = { Text("All") })
                            Spacer(Modifier.width(8.dp))
                            FilterChip(selected = showUnreadOnly, onClick = { showUnreadOnly = true }, label = { Text("Unread") })
                        }
                        if (!isDefault && internetConversations.isEmpty()) {
                            Text("MitraChat ko default SMS app banane par SMS conversations yahan dikhenge.", color = Muted, modifier = Modifier.padding(20.dp))
                        } else if (visibleItems.isEmpty() && internetConversations.isEmpty()) {
                            Text(if (showUnreadOnly) "No unread conversations." else "Abhi koi conversation nahi hai.", color = Muted, modifier = Modifier.padding(20.dp))
                        } else {
                            LazyColumn(modifier = Modifier.weight(1f)) {
                                items(combinedChatRows, key = { it.key }) { row ->
                                    val conversation = row.internet
                                    if (conversation != null) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)
                                                .background(
                                                    Brush.linearGradient(if (darkGlass) listOf(Color(0xFF293A54).copy(alpha = 0.88f), Color(0xFF18263B).copy(alpha = 0.76f)) else listOf(Color.White.copy(alpha = 0.76f), Color(0xFFDCEBFA).copy(alpha = 0.34f))),
                                                    RoundedCornerShape(24.dp)
                                                )
                                                .border(1.dp, if (darkGlass) Color(0xFF9ABCE8).copy(alpha = 0.42f) else GlassBorder, RoundedCornerShape(24.dp))
                                                .clickable {
                                                    selectedInternetConversationId = conversation.id
                                                    selectedInternetPeerName = conversation.peerName
                                                    selectedAddress = null
                                                    replyText = ""
                                                    replyStatus = ""
                                                }.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(Modifier.size(54.dp).background(if (darkGlass) Color(0xFF344968) else Color(0xFFDCE8EF), CircleShape), contentAlignment = Alignment.Center) {
                                                Text(conversation.peerName.take(1).uppercase(), color = Brand, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(conversation.peerName, color = if (darkGlass) Color(0xFFF3F6FF) else Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                    Spacer(Modifier.width(5.dp))
                                                    Text("✓", color = Color(0xFF2386D8), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                                }
                                                Text(conversation.lastMessage.ifBlank { "Internet chat connected" }, color = Muted, fontSize = 13.sp, maxLines = 1)
                                            }
                                            Text("NET", color = Brand, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        }
                                    } else {
                                        val sms = row.sms
                                        if (sms != null) {
                                            SmsRow(sms, contactNames[sms.address], darkGlass) {
                                                selectedAddress = sms.address
                                                replyStatus = ""
                                                replyText = ""
                                                scope.launch {
                                                    withContext(Dispatchers.IO) {
                                                        val values = ContentValues().apply { put(Telephony.Sms.READ, 1) }
                                                        activity.contentResolver.update(
                                                            Telephony.Sms.CONTENT_URI,
                                                            values,
                                                            "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.READ} = 0",
                                                            arrayOf(sms.address)
                                                        )
                                                    }
                                                    smsItems = withContext(Dispatchers.IO) { loadSms(activity) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (selectedAddress == null && selectedInternetConversationId == null) {
                    if (showContacts || selectedTab == "Contacts") {
                        Text("Saved contacts • ${allContacts.size}", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 22.dp, top = 18.dp, bottom = 10.dp))
                        val visibleContacts = remember(allContacts, search) {
                            allContacts.filter {
                                it.name.contains(search, ignoreCase = true) || it.number.contains(search, ignoreCase = true)
                            }
                        }
                        if (!contactsGranted) {
                            Text("Contacts permission allow karo, phir saved contacts yahan dikhenge.", color = if (darkGlass) Color(0xFFB7C4D9) else Muted, modifier = Modifier.padding(22.dp))
                        } else if (visibleContacts.isEmpty()) {
                            Text(if (search.isBlank()) "No saved contacts found." else "No matching contacts found.", color = Muted, modifier = Modifier.padding(22.dp))
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(visibleContacts, key = { it.number }) { contact ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            selectedAddress = contact.number
                                            replyStatus = ""
                                            replyText = ""
                                        }.padding(horizontal = 18.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier.size(52.dp).background(Color(0xFFDCE8EF), CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(contact.name.take(1).uppercase(), color = Brand, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                        Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
                                            Text(contact.name, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                            Text(contact.number, color = Muted, fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Text(if (isDefault) "SMS messages" else "Ready to set up", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 22.dp, top = 18.dp, bottom = 10.dp))
                        Text(inboxStatus, color = if (darkGlass) Color(0xFFB7C4D9) else Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 22.dp, vertical = 4.dp))
                        val visibleItems = remember(smsItems, showUnreadOnly, search, contactNames) {
                            smsItems.filter { (!showUnreadOnly || (it.type == Telephony.Sms.MESSAGE_TYPE_INBOX && !it.read)) && (it.address.contains(search, ignoreCase = true) || it.body.contains(search, ignoreCase = true) || (contactNames[it.address]?.contains(search, ignoreCase = true) == true)) }
                        }
                        if (isDefault && visibleItems.isEmpty()) {
                            Text(if (showUnreadOnly) "No unread SMS found." else "No matching SMS found.", color = Muted, modifier = Modifier.padding(22.dp))
                        } else if (isDefault) {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(visibleItems) { sms -> SmsRow(sms, contactNames[sms.address], darkGlass) {
                                    selectedAddress = sms.address
                                    replyStatus = ""
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            val values = ContentValues().apply { put(Telephony.Sms.READ, 1) }
                                            activity.contentResolver.update(
                                                Telephony.Sms.CONTENT_URI,
                                                values,
                                                "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.READ} = 0",
                                                arrayOf(sms.address)
                                            )
                                        }
                                        smsItems = withContext(Dispatchers.IO) { loadSms(activity) }
                                    }
                                } }
                            }
                        }
                    }
                } else if (selectedInternetConversationId != null) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth()
                            .background((if (darkGlass) Color(0xFF0E1727) else Color.White).copy(alpha = 0.20f), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                            .padding(horizontal = 12.dp)
                    ) {
                        items(internetMessages, key = { it.id }) { msg ->
                            val outgoing = msg.senderUid == signedInUid
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start
                            ) {
                                Surface(
                                    color = if (darkGlass) {
                                        if (outgoing) Color(0xFF244A70).copy(alpha = 0.88f) else Color(0xFF263247).copy(alpha = 0.88f)
                                    } else if (outgoing) GlassBlue else GlassSurface,
                                    shape = RoundedCornerShape(18.dp),
                                    modifier = Modifier.widthIn(max = 300.dp)
                                        .border(1.dp, if (darkGlass) Color(0xFF9ABCE8).copy(alpha = 0.42f) else GlassBorder, RoundedCornerShape(18.dp))
                                ) {
                                    Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
                                        Text(msg.text, color = if (darkGlass) Color(0xFFF1F5FC) else Ink, fontSize = 15.sp)
                                        Text(
                                            java.text.SimpleDateFormat("hh:mm a", java.util.Locale.getDefault()).format(java.util.Date(msg.sentAt)),
                                            color = if (darkGlass) Color(0xFFB7C4D9) else Muted,
                                            fontSize = 10.sp,
                                            modifier = Modifier.align(Alignment.End)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (replyStatus.isNotBlank()) Text(replyStatus, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                            .background(if (darkGlass) Color(0xFF26364F).copy(alpha = 0.88f) else Color.White.copy(alpha = 0.76f), RoundedCornerShape(30.dp))
                            .border(1.dp, if (darkGlass) Color(0xFF9ABCE8).copy(alpha = 0.48f) else GlassBorder, RoundedCornerShape(30.dp))
                            .padding(start = 8.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = replyText,
                            onValueChange = { replyText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Internet message", color = if (darkGlass) Color(0xFFB7C4D9) else Muted) },
                            shape = RoundedCornerShape(22.dp),
                            maxLines = 4,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                cursorColor = Brand
                            )
                        )
                        Box(
                            modifier = Modifier.size(44.dp)
                                .background(if (replyText.isNotBlank()) Brand else Brand.copy(alpha = 0.48f), CircleShape)
                                .clickable(enabled = replyText.isNotBlank()) {
                                    val textToSend = replyText.trim()
                                    val uid = FirebaseAuth.getInstance().currentUser?.uid
                                    val conversationId = selectedInternetConversationId
                                    if (uid != null && conversationId != null && textToSend.isNotBlank()) {
                                        replyText = ""
                                        replyStatus = "Sending..."
                                        val db = FirebaseFirestore.getInstance()
                                        val conversationRef = db.collection("conversations").document(conversationId)
                                        val messageRef = conversationRef.collection("messages").document()
                                        val batch = db.batch()
                                        batch.set(messageRef, mapOf(
                                            "senderId" to uid,
                                            "text" to textToSend,
                                            "createdAt" to FieldValue.serverTimestamp(),
                                            "type" to "text"
                                        ))
                                        batch.update(conversationRef, mapOf(
                                            "lastMessage" to textToSend,
                                            "lastMessageAt" to FieldValue.serverTimestamp()
                                        ))
                                        batch.commit()
                                            .addOnSuccessListener { replyStatus = "" }
                                            .addOnFailureListener { error -> replyStatus = error.localizedMessage ?: "Message send nahi hua." }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) { Text("➤", color = Color.White, fontSize = 19.sp) }
                    }
                } else {
                    val threadItems = remember(smsItems, selectedAddress) {
                        smsItems.filter { sms -> PhoneNumberUtils.compare(sms.address, selectedAddress.orEmpty()) }.sortedBy { it.date }
                    }
                    LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth().background((if (darkGlass) Color(0xFF0E1727) else Color.White).copy(alpha = 0.20f), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).padding(horizontal = 12.dp)) {
                        itemsIndexed(threadItems, key = { _, sms -> sms.id }) { index, sms ->
                            val outgoing = isOutgoingMessage(activity, sms)
                            val dateFormat = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.getDefault())
                            val dayFormat = java.text.SimpleDateFormat("EEE, dd MMM", java.util.Locale.getDefault())
                            val showDay = index == 0 || dateFormat.format(java.util.Date(threadItems[index - 1].date)) != dateFormat.format(java.util.Date(sms.date))
                            if (showDay) {
                                Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp), horizontalArrangement = Arrangement.Center) {
                                    Surface(color = Color(0xFFE1E7EE), shape = RoundedCornerShape(16.dp)) {
                                        Text(dayFormat.format(java.util.Date(sms.date)), color = Muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
                                    }
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start) {
                                Surface(
                                    color = if (darkGlass) { if (outgoing) Color(0xFF244A70).copy(alpha = 0.76f) else Color(0xFF263247).copy(alpha = 0.76f) } else if (outgoing) GlassBlue else GlassSurface,
                                    shape = RoundedCornerShape(
                                        topStart = 18.dp, topEnd = 18.dp,
                                        bottomStart = if (outgoing) 18.dp else 5.dp,
                                        bottomEnd = if (outgoing) 5.dp else 18.dp
                                    ),
                                    shadowElevation = 5.dp,
                                    modifier = Modifier.widthIn(max = 300.dp).border(1.dp, if (darkGlass) Color(0xFF9ABCE8).copy(alpha = 0.42f) else GlassBorder, RoundedCornerShape(18.dp))
                                ) {
                                    Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
                                        Text(sms.body, color = if (darkGlass) Color(0xFFF1F5FC) else Ink, fontSize = 15.sp)
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End, modifier = Modifier.align(Alignment.End)) {
                                            Text(java.text.SimpleDateFormat("hh:mm a", java.util.Locale.getDefault()).format(java.util.Date(sms.date)), color = if (darkGlass) Color(0xFFB7C4D9) else Muted, fontSize = 10.sp)
                                            if (outgoing) {
                                                Spacer(Modifier.width(5.dp))
                                                Text(
                                                    when (sms.type) {
                                                        Telephony.Sms.MESSAGE_TYPE_SENT -> {
                                                            val key = "content://sms/" + sms.id
                                                            when {
                                                                activity.getSharedPreferences("sms_delivery", Context.MODE_PRIVATE).getBoolean(key, false) -> "✓✓ Delivered"
                                                                activity.getSharedPreferences("sms_delivery", Context.MODE_PRIVATE).contains(key) -> "✓ Sent"
                                                                else -> "✓ Sent"
                                                            }
                                                        }
                                                        Telephony.Sms.MESSAGE_TYPE_FAILED -> "✕ Failed"
                                                        else -> "◷ Sending"
                                                    },
                                                    color = if (sms.type == Telephony.Sms.MESSAGE_TYPE_FAILED) Color(0xFFB3261E) else Muted,
                                                    fontSize = 10.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (replyStatus.isNotBlank()) Text(replyStatus, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                            .background(
                                if (darkGlass) Color(0xFF26364F).copy(alpha = 0.88f) else Color.White.copy(alpha = 0.76f),
                                RoundedCornerShape(30.dp)
                            )
                            .border(1.dp, if (darkGlass) Color(0xFF9ABCE8).copy(alpha = 0.48f) else GlassBorder, RoundedCornerShape(30.dp))
                            .padding(start = 8.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("+", color = if (darkGlass) Color(0xFFB9D8FF) else Brand, fontSize = 25.sp,
                            modifier = Modifier.clickable { replyStatus = "Attachment options coming soon." }.padding(horizontal = 8.dp))
                        OutlinedTextField(
                            value = replyText,
                            onValueChange = { replyText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Text message", color = if (darkGlass) Color(0xFFB7C4D9) else Muted) },
                            shape = RoundedCornerShape(22.dp),
                            maxLines = 4,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                cursorColor = Brand
                            )
                        )
                        Box(
                            modifier = Modifier.size(44.dp)
                                .background(if (replyText.isNotBlank()) Brand else Brand.copy(alpha = 0.48f), CircleShape)
                                .clickable(enabled = replyText.isNotBlank()) {
                                    val text = replyText.trim()
                                    val number = selectedAddress.orEmpty()
                                    if (text.isNotBlank() && number.isNotBlank()) {
                                        try {
                                            val values = ContentValues().apply {
                                                put(Telephony.Sms.ADDRESS, number); put(Telephony.Sms.BODY, text)
                                                put(Telephony.Sms.DATE, System.currentTimeMillis()); put(Telephony.Sms.READ, 1)
                                                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_QUEUED)
                                            }
                                            val uri = activity.contentResolver.insert(Telephony.Sms.Outbox.CONTENT_URI, values)
                                            markOutgoingMessage(activity, uri)
                                            sendSmsWithStatus(activity, number, text, uri)
                                            replyText = ""; replyStatus = ""
                                            scope.launch { smsItems = withContext(Dispatchers.IO) { loadSms(activity) } }
                                        } catch (error: Exception) { replyStatus = "SMS send nahi hua. SIM/network check karo." }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("➤", color = Color.White, fontSize = 19.sp)
                        }
                    }
                }
                }

            if (selectedAddress == null && selectedInternetConversationId == null && !showSettings && selectedTab != "Chats") FloatingActionButton(
                onClick = { showActions = true },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = 88.dp),
                containerColor = Brand,
                contentColor = Color.White
            ) {
                Text("+", fontSize = 30.sp, fontWeight = FontWeight.Light)
            }
            if (selectedAddress == null && selectedInternetConversationId == null && !showSettings) {
                val navBg = if (darkGlass) Color(0xFF1B2940).copy(alpha = 0.92f) else Color.White.copy(alpha = 0.78f)
                val navText = if (darkGlass) Color(0xFFEAF2FF) else Ink
                Row(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)
                        .background(navBg, RoundedCornerShape(26.dp))
                        .border(1.dp, GlassBorder, RoundedCornerShape(26.dp))
                        .padding(horizontal = 5.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf("Chats", "Contacts", "Settings").forEach { tab ->
                        Column(
                            modifier = Modifier.weight(1f).clickable {
                                selectedTab = tab
                                selectedAddress = null
                                selectedInternetConversationId = null
                                replyText = ""
                                showContacts = tab == "Contacts"
                                showSettings = tab == "Settings"
                                if (tab == "Contacts" && !contactsGranted) contactsPermissionLauncher.launch(android.Manifest.permission.READ_CONTACTS)
                            }.padding(vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                when (tab) { "Chats" -> "◉"; "Contacts" -> "◎"; else -> "⚙" },
                                color = if (selectedTab == tab) Brand else navText,
                                fontSize = 19.sp
                            )
                            Text(tab, color = if (selectedTab == tab) Brand else navText, fontSize = 10.sp, fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
            }
            if (showSettings) {
                val panel = if (darkGlass) Color(0xFF26364F).copy(alpha = 0.86f) else Color.White.copy(alpha = 0.66f)
                val primaryText = if (darkGlass) Color(0xFFF3F6FF) else Ink
                val secondaryText = if (darkGlass) Color(0xFFB7C4D9) else Muted
                val outline = if (darkGlass) Color(0xFF9ABCE8).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.9f)
                Column(
                    modifier = Modifier.fillMaxSize()
                        .background(Brush.linearGradient(if (darkGlass) listOf(Color(0xFF080D18), Color(0xFF111A2B), Color(0xFF101522)) else listOf(Color(0xFFEAF3FF), Color(0xFFF7F1FF), Color(0xFFE8F7F7))))
                        .padding(horizontal = 18.dp, vertical = 18.dp)
                        .verticalScroll(androidx.compose.foundation.rememberScrollState())
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
                        Text("‹", fontSize = 34.sp, color = primaryText, modifier = Modifier.clickable { showSettings = false; selectedTab = "Chats" }.padding(end = 12.dp))
                        Column {
                            Text("Settings", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = primaryText)
                            Text("Everything in one place", fontSize = 13.sp, color = secondaryText)
                        }
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth().border(1.dp, outline, RoundedCornerShape(26.dp)),
                        shape = RoundedCornerShape(26.dp),
                        colors = CardDefaults.cardColors(containerColor = panel)
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text("APPEARANCE", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = secondaryText, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
                            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("◐", fontSize = 22.sp, color = primaryText, modifier = Modifier.padding(end = 14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Dark Liquid Glass", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                                    Text(if (darkGlass) "Dark theme enabled" else "Light theme enabled", fontSize = 12.sp, color = secondaryText)
                                }
                                Switch(checked = darkGlass, onCheckedChange = {
                                    darkGlass = it
                                    activity.getSharedPreferences("mitra_settings", Context.MODE_PRIVATE).edit().putBoolean("dark_glass", it).apply()
                                })
                            }
                            HorizontalDivider(color = outline.copy(alpha = 0.55f))
                            Text("MESSAGING", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = secondaryText, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("▤", fontSize = 22.sp, color = primaryText, modifier = Modifier.padding(end = 14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Chat preferences", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                                    Text("Bubble and font customization", fontSize = 12.sp, color = secondaryText)
                                }
                                Text("Soon", fontSize = 11.sp, color = secondaryText)
                            }
                            HorizontalDivider(color = outline.copy(alpha = 0.55f))
                            Text("ALERTS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = secondaryText, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                            Row(Modifier.fillMaxWidth().clickable {
                                val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.packageName)
                                activity.startActivity(intent)
                            }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("♢", fontSize = 22.sp, color = primaryText, modifier = Modifier.padding(end = 14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Notifications", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                                    Text("Sound, alerts and Android notification controls", fontSize = 12.sp, color = secondaryText)
                                }
                                Text("›", fontSize = 24.sp, color = secondaryText)
                            }
                            HorizontalDivider(color = outline.copy(alpha = 0.55f))
                            Text("PRIVACY & APP", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = secondaryText, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                            Row(Modifier.fillMaxWidth().clickable {
                                activity.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + activity.packageName)))
                            }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("⌑", fontSize = 22.sp, color = primaryText, modifier = Modifier.padding(end = 14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("App permissions & privacy", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                                    Text("Review permissions and app access", fontSize = 12.sp, color = secondaryText)
                                }
                                Text("›", fontSize = 24.sp, color = secondaryText)
                            }
                            HorizontalDivider(color = outline.copy(alpha = 0.55f))
                            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("✉", fontSize = 22.sp, color = primaryText, modifier = Modifier.padding(end = 14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Default SMS status", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                                    Text(if (isDefault) "MitraChat is your default SMS app" else "MitraChat is not the default SMS app", fontSize = 12.sp, color = secondaryText)
                                }
                                Text(if (isDefault) "Active" else "Inactive", fontSize = 11.sp, color = if (isDefault) Color(0xFF45B987) else secondaryText)
                            }
                            HorizontalDivider(color = outline.copy(alpha = 0.55f))
                            Text("ABOUT", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = secondaryText, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("ⓘ", fontSize = 22.sp, color = primaryText, modifier = Modifier.padding(end = 14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("MitraChat", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                                    Text("Version 1.0 • SMS messaging app", fontSize = 12.sp, color = secondaryText)
                                }
                            }
                        }
                    }
                    Text("More customization options will be added here as they become available.", color = secondaryText, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 20.dp))
                }
            }
        }
    }

    if (showDefaultPrompt && !isDefault) {
        AlertDialog(
            onDismissRequest = { showDefaultPrompt = false },
            title = { Text("Set MitraChat as default SMS app?") },
            text = { Text("MitraChat ko SMS padhne aur SIM se SMS bhejne ke liye default SMS app banana zaroori hai.") },
            confirmButton = {
                TextButton(onClick = {
                    showDefaultPrompt = false
                    requestSmsRole()
                }) { Text("Set as default") }
            },
            dismissButton = {
                TextButton(onClick = { showDefaultPrompt = false }) { Text("Not now") }
            }
        )
    }

    if (showActions) {
        AlertDialog(
            onDismissRequest = { showActions = false },
            title = { Text("Create new") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        showActions = false
                        showContacts = true
                        if (!contactsGranted) contactsPermissionLauncher.launch(android.Manifest.permission.READ_CONTACTS)
                    }, modifier = Modifier.fillMaxWidth()) { Text("Contacts") }
                    TextButton(onClick = {
                        showActions = false
                        showInternetAuth = true
                        internetAuthStatus = ""
                    }, modifier = Modifier.fillMaxWidth()) { Text("Internet Chat") }
                    TextButton(onClick = {
                        showActions = false
                        if (FirebaseAuth.getInstance().currentUser == null) {
                            showInternetAuth = true
                            internetAuthStatus = "Pehle apne MitraChat account mein login karo."
                        } else {
                            showInviteDialog = true
                            inviteStatus = ""
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Invite / join Internet Chat") }
                    TextButton(onClick = {
                        showActions = false
                        showContacts = false
                        search = ""
                        phoneNumber = ""
                        message = ""
                        status = ""
                        if (isDefault) showCompose = true else showDefaultPrompt = true
                    }, modifier = Modifier.fillMaxWidth()) { Text("New SMS") }
                }
            },
            confirmButton = {
                TextButton(onClick = { showActions = false }) { Text("Close") }
            }
        )
    }

    if (showInternetAuth) {
        AlertDialog(
            onDismissRequest = { showInternetAuth = false },
            title = { Text("MitraChat Internet") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 470.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Text("Free internet messaging between MitraChat users", fontSize = 13.sp, color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { internetRegisterMode = true; internetAuthStatus = "" }) {
                            Text("Create account", fontWeight = if (internetRegisterMode) FontWeight.Bold else FontWeight.Normal)
                        }
                        TextButton(onClick = { internetRegisterMode = false; internetAuthStatus = "" }) {
                            Text("Login", fontWeight = if (!internetRegisterMode) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                    if (internetRegisterMode) {
                        OutlinedTextField(
                            value = internetName,
                            onValueChange = { internetName = it },
                            label = { Text("Your name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = internetPhone,
                        onValueChange = { internetPhone = it.filter { ch -> ch.isDigit() || ch == '+' }.take(16) },
                        label = { Text("Mobile number") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = internetPassword,
                        onValueChange = { internetPassword = it },
                        label = { Text("Password") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (internetRegisterMode) {
                        OutlinedTextField(
                            value = internetConfirmPassword,
                            onValueChange = { internetConfirmPassword = it },
                            label = { Text("Confirm password") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(
                        "No OTP and no separate MitraChat ID. Mobile number will be the account name. Number ownership will not be verified.",
                        fontSize = 11.sp,
                        color = Muted
                    )
                    Text(
                        "No OTP: anyone could register a number they do not own. Do not use this for sensitive accounts.",
                        fontSize = 11.sp,
                        color = Brand
                    )
                    if (internetAuthStatus.isNotBlank()) {
                        Text(internetAuthStatus, fontSize = 12.sp, color = Brand)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !internetAuthBusy,
                    onClick = {
                        val digits = internetPhone.filter { it.isDigit() }
                        val localNumber = when {
                            digits.length == 12 && digits.startsWith("91") -> digits.drop(2)
                            digits.length == 10 -> digits
                            else -> ""
                        }
                        when {
                            localNumber.isBlank() -> internetAuthStatus = "India ka valid 10-digit mobile number bharo."
                            internetPassword.length < 8 -> internetAuthStatus = "Password kam se kam 8 characters ka rakho."
                            internetRegisterMode && internetName.isBlank() -> internetAuthStatus = "Apna naam bharo."
                            internetRegisterMode && internetPassword != internetConfirmPassword -> internetAuthStatus = "Dono password match nahi karte."
                            else -> {
                                internetAuthBusy = true
                                internetAuthStatus = "Connecting securely..."
                                val auth = FirebaseAuth.getInstance()
                                val emailAlias = localNumber + "@users.mitrachat.app"
                                if (internetRegisterMode) {
                                    auth.createUserWithEmailAndPassword(emailAlias, internetPassword)
                                        .addOnCompleteListener { task ->
                                            if (task.isSuccessful) {
                                                val user = auth.currentUser
                                                if (user == null) {
                                                    internetAuthStatus = "Account bana, lekin profile session nahi mila. Dobara login karo."
                                                    internetAuthBusy = false
                                                } else {
                                                    val profile = hashMapOf(
                                                        "uid" to user.uid,
                                                        "name" to internetName.trim(),
                                                        "phone" to "+91" + localNumber,
                                                        "createdAt" to System.currentTimeMillis()
                                                    )
                                                    FirebaseFirestore.getInstance().collection("users")
                                                        .document(user.uid).set(profile)
                                                        .addOnSuccessListener {
                                                            internetAuthStatus = "Account created! Welcome, " + internetName.trim() + ". Number verified nahi hai."
                                                            internetAuthBusy = false
                                                        }
                                                        .addOnFailureListener { error ->
                                                            internetAuthStatus = "Account bana, profile save nahi hua: " + (error.localizedMessage ?: "try again")
                                                            internetAuthBusy = false
                                                        }
                                                }
                                            } else {
                                                internetAuthStatus = task.exception?.localizedMessage ?: "Account create nahi hua. Firebase setup check karo."
                                                internetAuthBusy = false
                                            }
                                        }
                                } else {
                                    auth.signInWithEmailAndPassword(emailAlias, internetPassword)
                                        .addOnCompleteListener { task ->
                                            internetAuthStatus = if (task.isSuccessful) {
                                                "Login successful! Welcome back."
                                            } else {
                                                task.exception?.localizedMessage ?: "Login nahi hua. Number/password check karo."
                                            }
                                            internetAuthBusy = false
                                        }
                                }
                            }
                        }
                    }
                ) {
                    Text(if (internetAuthBusy) "Please wait..." else if (internetRegisterMode) "Create account" else "Login")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInternetAuth = false }) { Text("Close") }
            }
        )
    }

    if (showInviteDialog) {
        AlertDialog(
            onDismissRequest = { if (!inviteBusy) showInviteDialog = false },
            title = { Text("Connect on MitraChat") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Ek private invite code share karo ya kisi ka code enter karke Internet conversation connect karo.", fontSize = 13.sp, color = Muted)
                    if (inviteCode.isNotBlank()) {
                        Text("Your invite code", fontWeight = FontWeight.SemiBold)
                        Surface(color = Color(0xFFE8F1FC), shape = RoundedCornerShape(12.dp)) {
                            Text(inviteCode, modifier = Modifier.fillMaxWidth().padding(12.dp), color = Ink, fontWeight = FontWeight.Bold)
                        }
                        TextButton(
                            enabled = !inviteBusy,
                            onClick = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, "Join me on MitraChat. Open MitraChat > Create new > Invite / join Internet Chat and enter this one-time code: $inviteCode")
                                }
                                activity.startActivity(Intent.createChooser(share, "Share MitraChat invite"))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Share invite code") }
                    }
                    OutlinedTextField(
                        value = inviteInput,
                        onValueChange = { inviteInput = it.filter { ch -> ch.isLetterOrDigit() }.take(48).uppercase() },
                        label = { Text("Friend's invite code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (inviteStatus.isNotBlank()) {
                        Text(inviteStatus, fontSize = 12.sp, color = Brand)
                    }
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(
                        enabled = !inviteBusy,
                        onClick = {
                            val user = FirebaseAuth.getInstance().currentUser
                            if (user == null) {
                                inviteStatus = "Pehle login karo."
                            } else {
                                inviteBusy = true
                                inviteStatus = "Secure invite bana rahe hain..."
                                val token = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }
                                    .joinToString("") { byte -> "%02X".format(byte) }
                                val db = FirebaseFirestore.getInstance()
                                db.collection("users").document(user.uid).get()
                                    .addOnSuccessListener { profile ->
                                        val invite = hashMapOf(
                                            "ownerUid" to user.uid,
                                            "ownerName" to (profile.getString("name") ?: "MitraChat user"),
                                            "createdAt" to FieldValue.serverTimestamp(),
                                            "usedBy" to ""
                                        )
                                        db.collection("invites").document(token).set(invite)
                                            .addOnSuccessListener {
                                                inviteCode = token
                                                inviteStatus = "Invite ready. Is code ko sirf usi person ke saath share karo jise connect karna hai."
                                                inviteBusy = false
                                            }
                                            .addOnFailureListener { error ->
                                                inviteStatus = error.localizedMessage ?: "Invite create nahi hua."
                                                inviteBusy = false
                                            }
                                    }
                                    .addOnFailureListener { error ->
                                        inviteStatus = error.localizedMessage ?: "Profile load nahi hua."
                                        inviteBusy = false
                                    }
                            }
                        }
                    ) { Text(if (inviteBusy) "Please wait..." else "Create invite") }
                    TextButton(
                        enabled = !inviteBusy && inviteInput.length == 48,
                        onClick = {
                            val user = FirebaseAuth.getInstance().currentUser
                            val token = inviteInput.trim().uppercase()
                            if (user == null) {
                                inviteStatus = "Pehle login karo."
                            } else {
                                inviteBusy = true
                                inviteStatus = "Invite verify kar rahe hain..."
                                val db = FirebaseFirestore.getInstance()
                                val inviteRef = db.collection("invites").document(token)
                                db.runTransaction { transaction ->
                                    val myProfile = transaction.get(db.collection("users").document(user.uid))
                                    val inviteSnapshot = transaction.get(inviteRef)
                                    val ownerUid = inviteSnapshot.getString("ownerUid")
                                    val usedBy = inviteSnapshot.getString("usedBy")
                                    if (!inviteSnapshot.exists() || ownerUid.isNullOrBlank()) {
                                        throw IllegalStateException("Invite code valid nahi hai.")
                                    }
                                    if (!usedBy.isNullOrEmpty()) {
                                        throw IllegalStateException("Ye invite code pehle use ho chuka hai.")
                                    }
                                    if (ownerUid == user.uid) {
                                        throw IllegalStateException("Apna invite code khud use nahi kar sakte.")
                                    }
                                    val participants = listOf(user.uid, ownerUid).sorted()
                                    val conversationId = participants.joinToString("_")
                                    val conversationRef = db.collection("conversations").document(conversationId)
                                    val existingConversation = transaction.get(conversationRef)
                                    transaction.update(inviteRef, mapOf(
                                        "usedBy" to user.uid,
                                        "redeemedAt" to FieldValue.serverTimestamp()
                                    ))
                                    if (!existingConversation.exists()) {
                                        transaction.set(conversationRef, mapOf(
                                            "participants" to participants,
                                            "participantNames" to mapOf(
                                                user.uid to (myProfile.getString("name") ?: "MitraChat user"),
                                                ownerUid to (inviteSnapshot.getString("ownerName") ?: "MitraChat user")
                                            ),
                                            "createdAt" to FieldValue.serverTimestamp(),
                                            "lastMessage" to "",
                                            "lastMessageAt" to FieldValue.serverTimestamp()
                                        ))
                                    }
                                    conversationId
                                }.addOnSuccessListener {
                                    inviteStatus = "Connected! Internet conversation ka secure link ban gaya hai."
                                    inviteBusy = false
                                    inviteInput = ""
                                }.addOnFailureListener { error ->
                                    inviteStatus = error.localizedMessage ?: "Invite connect nahi hua."
                                    inviteBusy = false
                                }
                            }
                        }
                    ) { Text("Join conversation") }
                }
            },
            dismissButton = {
                TextButton(onClick = { if (!inviteBusy) showInviteDialog = false }) { Text("Close") }
            }
        )
    }

    if (showCompose) {
        AlertDialog(
            onDismissRequest = { showCompose = false },
            title = { Text("New SMS") },
            text = {
                Column {
                    OutlinedTextField(
                        value = phoneNumber,
                        onValueChange = { phoneNumber = it },
                        label = { Text("Phone number") },
                        singleLine = true
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = message,
                        onValueChange = { message = it },
                        label = { Text("Message") }
                    )
                    if (status.isNotBlank()) {
                        Text(status, color = Muted, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val number = phoneNumber.trim()
                    val text = message.trim()
                    if (number.isBlank() || text.isBlank()) {
                        status = "Enter a phone number and message."
                    } else {
                        try {
                            val values = ContentValues().apply {
                                put(Telephony.Sms.ADDRESS, number)
                                put(Telephony.Sms.BODY, text)
                                put(Telephony.Sms.DATE, System.currentTimeMillis())
                                put(Telephony.Sms.READ, 1)
                                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_QUEUED)
                            }
                            val uri = activity.contentResolver.insert(Telephony.Sms.Outbox.CONTENT_URI, values)
                            markOutgoingMessage(activity, uri)
                            sendSmsWithStatus(activity, number, text, uri)
                            scope.launch {
                                smsItems = withContext(Dispatchers.IO) { loadSms(activity) }
                            }
                            showCompose = false
                        } catch (error: Exception) {
                            status = "Could not send SMS. Check SIM and network."
                        }
                    }
                }) { Text("Send") }
            },
            dismissButton = {
                TextButton(onClick = { showCompose = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SmsRow(sms: SmsItem, displayName: String?, darkGlass: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)
            .background(
                Brush.linearGradient(if (darkGlass) listOf(Color(0xFF293A54).copy(alpha = 0.88f), Color(0xFF18263B).copy(alpha = 0.76f), Color(0xFF344968).copy(alpha = 0.62f)) else listOf(Color.White.copy(alpha = 0.76f), Color(0xFFDCEBFA).copy(alpha = 0.34f), Color.White.copy(alpha = 0.58f))),
                RoundedCornerShape(24.dp)
            )
            .border(1.dp, if (darkGlass) Color(0xFF9ABCE8).copy(alpha = 0.42f) else GlassBorder, RoundedCornerShape(24.dp))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(54.dp).background(if (darkGlass) Color(0xFF344968) else Color(0xFFDCE8EF), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text((displayName ?: sms.address).take(1).uppercase(), color = if (darkGlass) Color(0xFFB9D8FF) else Brand, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(modifier = Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.Center) {
            Text(displayName ?: sms.address, color = if (darkGlass) Color(0xFFF3F6FF) else Ink, fontSize = 16.sp, fontWeight = if (!sms.read && sms.type == Telephony.Sms.MESSAGE_TYPE_INBOX) FontWeight.Bold else FontWeight.SemiBold)
            Spacer(modifier = Modifier.size(4.dp))
            Text(sms.body, color = if (darkGlass) Color(0xFFB7C4D9) else Muted, fontSize = 13.sp, fontWeight = if (!sms.read && sms.type == Telephony.Sms.MESSAGE_TYPE_INBOX) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
        }
    }
}
