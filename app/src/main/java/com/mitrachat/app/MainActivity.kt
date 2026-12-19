package com.mitrachat.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF202124)
private val Muted = Color(0xFF687078)
private val Brand = Color(0xFF176B87)
private val Canvas = Color(0xFFF7F9FC)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Brand,
                background = Canvas,
                surface = Color.White
            )) {
                MitraChatHome()
            }
        }
    }
}

private data class ChatPreview(
    val name: String,
    val message: String,
    val time: String,
    val initials: String
)

private val demoChats = listOf(
    ChatPreview("MitraChat", "Welcome! Your native app is ready to build.", "Now", "M"),
    ChatPreview("Messages", "Your conversations will appear here.", "—", "M")
)

@Composable
private fun MitraChatHome() {
    var search by remember { mutableStateOf("") }

    Surface(modifier = Modifier.fillMaxSize(), color = Canvas) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, top = 24.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("MitraChat", color = Ink, fontSize = 29.sp, fontWeight = FontWeight.SemiBold)
                        Text("Messages", color = Muted, fontSize = 14.sp)
                    }
                    Text("⋮", color = Ink, fontSize = 27.sp, modifier = Modifier.padding(horizontal = 8.dp))
                }

                TextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    singleLine = true,
                    placeholder = { Text("Search conversations") },
                    leadingIcon = { Text("⌕", fontSize = 23.sp, color = Muted) },
                    shape = RoundedCornerShape(28.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color(0xFFE9EEF3),
                        unfocusedContainerColor = Color(0xFFE9EEF3),
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    )
                )

                Text("Recent", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 22.dp, top = 18.dp, bottom = 10.dp))

                val visibleChats = demoChats.filter {
                    it.name.contains(search, ignoreCase = true) ||
                    it.message.contains(search, ignoreCase = true)
                }

                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(visibleChats) { chat -> ChatRow(chat) }
                }
            }

            FloatingActionButton(
                onClick = { },
                modifier = Modifier.align(Alignment.BottomEnd).padding(22.dp),
                containerColor = Brand,
                contentColor = Color.White
            ) {
                Text("+", fontSize = 30.sp, fontWeight = FontWeight.Light)
            }
        }
    }
}

@Composable
private fun ChatRow(chat: ChatPreview) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { }.padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(54.dp).background(Color(0xFFDCE8EF), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(chat.initials, color = Brand, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(modifier = Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.Center) {
            Text(chat.name, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.size(4.dp))
            Text(chat.message, color = Muted, fontSize = 13.sp, maxLines = 1)
        }
        Text(chat.time, color = Muted, fontSize = 12.sp)
    }
}
