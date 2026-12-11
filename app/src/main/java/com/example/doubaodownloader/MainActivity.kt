package com.example.doubaodownloader

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.doubaodownloader.data.LoadState
import com.example.doubaodownloader.data.SessionStore
import com.example.doubaodownloader.ui.LoginScreen
import com.example.doubaodownloader.ui.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels { MainViewModel.Factory(this) }

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 用户拒绝也不影响下载本身，只是通知栏不显示进度 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            MaterialTheme {
                AppRoot(viewModel, SessionStore(applicationContext))
            }
        }
    }
}

private enum class Screen { Main, Login }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(viewModel: MainViewModel, sessionStore: SessionStore) {
    var screen by remember { mutableStateOf(Screen.Main) }
    when (screen) {
        Screen.Main -> App(
            viewModel,
            onLogin = { screen = Screen.Login },
        )
        Screen.Login -> {
            BackHandler { screen = Screen.Main }
            LoginScreen(
                sessionStore = sessionStore,
                onLoggedIn = { viewModel.reloadSession(); screen = Screen.Main },
                onBack = { screen = Screen.Main },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(viewModel: MainViewModel, onLogin: () -> Unit) {
    val loggedIn by viewModel.loggedIn.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val images by viewModel.images.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) { if (loggedIn) viewModel.loadConversations() }
    LaunchedEffect(message) {
        message?.let { snackbarHostState.showSnackbar(it); viewModel.consumeMessage() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("豆包图片下载") },
                actions = {
                    if (loggedIn) {
                        TextButton(onClick = { viewModel.logout() }) { Text("退出登录") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (!loggedIn) {
            LoginGate(onLogin = onLogin)
        } else {
            when (val state = conversations) {
                LoadState.Idle, LoadState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                is LoadState.Error -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(state.message)
                        Button(onClick = { viewModel.loadConversations() }) { Text("重试") }
                    }
                }
                is LoadState.Success -> ConversationList(
                    items = state.data,
                    selected = selected,
                    onSelect = { viewModel.selectConversation(it) },
                    modifier = Modifier.padding(padding),
                )
            }
        }
    }

    if (selected != null) {
        ModalBottomSheet(onDismissRequest = { viewModel.selectConversation(selected!!) }, sheetState = sheetState) {
            ImageSheet(
                images = images,
                download = download,
                progress = progress,
                onDownload = { viewModel.downloadAll() },
                onCancel = { viewModel.cancelDownload() },
            )
        }
    }
}

@Composable
private fun LoginGate(onLogin: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("登录后批量下载会话内的全部无水印原图", style = MaterialTheme.typography.bodyLarge)
            Button(onClick = onLogin, modifier = Modifier.padding(top = 24.dp)) { Text("登录豆包") }
        }
    }
}

@Composable
private fun ConversationList(
    items: List<com.example.doubaodownloader.data.Conversation>,
    selected: com.example.doubaodownloader.data.Conversation?,
    onSelect: (com.example.doubaodownloader.data.Conversation) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        items(items, key = { it.id }) { item ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { onSelect(item) },
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("ID: ${item.id}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (selected?.id == item.id) Text("已选", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun ImageSheet(
    images: LoadState<List<com.example.doubaodownloader.data.GeneratedImage>>,
    download: LoadState<android.net.Uri>,
    progress: com.example.doubaodownloader.data.DownloadProgress,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        when (val state = images) {
            is LoadState.Success -> {
                Text("共 ${state.data.size} 张原图", style = MaterialTheme.typography.titleMedium)
                Button(onClick = onDownload, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    Text("下载全部并打包 ZIP")
                }
                if (download is LoadState.Loading) {
                    LinearProgressIndicator(
                        progress = { progress.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    )
                    Text("${progress.done}/${progress.total} ${progress.currentName}")
                    Text(
                        "下载在后台进行，可切到其他应用；进度见通知栏",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = onCancel) { Text("取消下载") }
                }
                if (download is LoadState.Success) Text("已保存到 Download/DoubaoDownloader")
                if (download is LoadState.Error) Text(download.message)
            }
            LoadState.Loading -> {
                Text("正在扫描会话图片…")
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            is LoadState.Error -> Text(state.message)
            LoadState.Idle -> Unit
        }
    }
}
