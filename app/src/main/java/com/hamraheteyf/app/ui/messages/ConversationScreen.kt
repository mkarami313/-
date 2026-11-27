package com.hamraheteyf.app.ui.messages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hamraheteyf.app.data.model.ConversationStatus
import com.hamraheteyf.app.data.model.Message
import com.hamraheteyf.app.data.model.ReportReason
import com.hamraheteyf.app.di.LocalAppContainer
import com.hamraheteyf.app.di.appViewModelFactory
import com.hamraheteyf.app.ui.common.ReportDialog
import com.hamraheteyf.app.ui.kit.*
import com.hamraheteyf.app.ui.theme.Dimens
import com.hamraheteyf.app.ui.theme.Expert

/**
 * One conversation. Restarting an ended conversation may hand back a new id from the server, so the
 * screen keeps the active id itself and re-keys its ViewModel when it changes.
 */
@Composable
fun ConversationScreen(conversationId: String, onBack: () -> Unit) {
    var activeId by rememberSaveable(conversationId) { mutableStateOf(conversationId) }
    key(activeId) { ConversationContent(activeId, onBack, onSwitch = { activeId = it }) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationContent(conversationId: String, onBack: () -> Unit, onSwitch: (String) -> Unit) {
    val container = LocalAppContainer.current
    val vm: ConversationViewModel = viewModel(key = "conv_$conversationId", factory = appViewModelFactory {
        ConversationViewModel(conversationId, container.conversationRepository, container.userRepository, container.reportRepository, container.serverApi)
    })
    val state by vm.state.collectAsState()
    val message by vm.message.collectAsState()
    val sending by vm.sending.collectAsState()
    val busy by vm.busy.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.clearMessage() } }

    var text by rememberSaveable(conversationId) { mutableStateOf("") }
    var replyTo by remember { mutableStateOf<Message?>(null) }
    var editing by remember { mutableStateOf<Message?>(null) }
    var confirmDelete by remember { mutableStateOf<Message?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val recorder = remember { VoiceRecorder(ctx) }
    var recording by remember { mutableStateOf(false) }
    var recSec by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) { onDispose { recorder.cancel() } }
    LaunchedEffect(recording) { while (recording) { recSec = recorder.elapsedSec(); kotlinx.coroutines.delay(300) } }
    val micPerm = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) recording = recorder.start() else android.widget.Toast.makeText(ctx, "برای پیامِ صوتی، اجازهٔ میکروفون لازم است.", android.widget.Toast.LENGTH_LONG).show()
    }
    val pickImg = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) pickImage(ctx, u)?.let { p -> vm.sendFile("image", p, "", replyTo?.id) { replyTo = null } }
    }
    val pickDoc = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) pickDocument(ctx, u)?.let { p -> vm.sendFile("file", p, "", replyTo?.id) { replyTo = null } }
    }
    var menu by remember { mutableStateOf(false) }
    var showReport by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var confirmEnd by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val lastId = state.messages.lastOrNull()?.id
    // Scroll to the newest message and tell the server I've seen it (on open and whenever one arrives).
    // notice + day separators + messages (must mirror the LazyColumn below)
    val lastIndex = state.messages.let { msgs ->
        msgs.size + msgs.indices.count { i -> i == 0 || !sameDay(msgs[i - 1].createdAt, msgs[i].createdAt) }
    }
    LaunchedEffect(lastId, state.conversation != null) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(lastIndex)
        vm.markRead()
    }

    val conv = state.conversation
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                AppTopBar(
                    title = state.otherName.ifBlank { "گفتگو" },
                    subtitle = when {
                        conv == null -> null
                        conv.status == ConversationStatus.ACCEPTED -> state.otherBadge?.label
                        else -> conv.status.label
                    },
                    onBack = onBack,
                    actions = {
                        if (state.isMuted) Icon(Icons.Outlined.NotificationsOff, "بی‌صدا", tint = muted(), modifier = Modifier.size(18.dp))
                        if (state.canCall && conv?.status == ConversationStatus.ACCEPTED && !state.otherBlocked) {
                            IconButton(onClick = {
                                ctx.startActivity(com.hamraheteyf.app.call.CallActivity.dialIntent(ctx, state.otherUserId.orEmpty(), state.otherName))
                            }) { Icon(Icons.Outlined.Call, "تماسِ صوتی", tint = MaterialTheme.colorScheme.primary) }
                        }
                        if (conv != null) Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "گزینه‌ها") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(if (state.isMuted) "لغوِ بی‌صدا" else "بی‌صدا کردن") }, onClick = { menu = false; vm.toggleMute() })
                                DropdownMenuItem(text = { Text("گزارشِ کاربر") }, onClick = { menu = false; showReport = true })
                                DropdownMenuItem(
                                    text = { Text(if (state.otherBlocked) "برداشتنِ مسدودیت" else "مسدودکردنِ کاربر") },
                                    onClick = { menu = false; if (state.otherBlocked) vm.unblockOther() else confirmBlock = true },
                                )
                                if (conv.status == ConversationStatus.ACCEPTED || conv.status == ConversationStatus.REQUESTED) {
                                    DropdownMenuItem(
                                        text = { Text("پایانِ گفتگو", color = MaterialTheme.colorScheme.error) },
                                        onClick = { menu = false; confirmEnd = true },
                                    )
                                }
                            }
                        }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        bottomBar = {
            if (conv != null) Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                Column(Modifier.navigationBarsPadding().imePadding()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    when (conv.status) {
                        ConversationStatus.REQUESTED -> if (state.isInitiator) {
                            FooterNote("درخواستِ شما فرستاده شد؛ در انتظارِ پذیرشِ ${state.otherName} هستید.")
                        } else {
                            Column(Modifier.padding(Dimens.gutter)) {
                                Text("${state.otherName} می‌خواهد با شما گفتگو کند.", style = MaterialTheme.typography.bodyMedium)
                                Spacer(Modifier.height(Dimens.s))
                                Row(horizontalArrangement = Arrangement.spacedBy(Dimens.s)) {
                                    Button(onClick = { vm.accept() }, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = Dimens.touch)) { Text("پذیرشِ گفتگو") }
                                    OutlinedButton(onClick = { vm.decline() }, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = Dimens.touch)) { Text("رد") }
                                }
                            }
                        }
                        ConversationStatus.ACCEPTED -> if (state.otherBlocked) {
                            FooterNote("این کاربر را مسدود کرده‌اید؛ تا برداشتنِ مسدودیت پیامی فرستاده نمی‌شود.")
                        } else {
                            Composer(
                                text = text, onText = { text = it }, sending = sending,
                                bar = when {
                                    editing != null -> "ویرایشِ پیام" to (editing!!.body)
                                    replyTo != null -> "پاسخ به " + (if (replyTo!!.senderId == state.currentUserId) "خودتان" else state.otherName) to previewOf(replyTo!!)
                                    else -> null
                                },
                                onCloseBar = { if (editing != null) text = ""; editing = null; replyTo = null },
                                recording = recording, recSec = recSec,
                                onAttachImage = { pickImg.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                onAttachFile = { pickDoc.launch(DOC_MIMES) },
                                onMic = {
                                    if (recording) {
                                        recording = false
                                        recorder.stop()?.let { p -> vm.sendFile("voice", p, "", replyTo?.id) { replyTo = null } }
                                    } else if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
                                        android.content.pm.PackageManager.PERMISSION_GRANTED) recording = recorder.start()
                                    else micPerm.launch(android.Manifest.permission.RECORD_AUDIO)
                                },
                                onCancelRecording = { recorder.cancel(); recording = false },
                                // Clear only what was sent: text typed while the send was in flight is kept.
                                onSend = {
                                    val sent = text
                                    val ed = editing
                                    if (ed != null) vm.edit(ed.id, sent) { editing = null; if (text == sent) text = "" }
                                    else vm.sendText(sent, replyTo?.id) { replyTo = null; if (text == sent) text = "" }
                                },
                            )
                        }
                        ConversationStatus.ENDED -> Column(Modifier.padding(Dimens.gutter), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("این گفتگو پایان یافته است.", style = MaterialTheme.typography.bodyMedium, color = muted())
                            Spacer(Modifier.height(Dimens.s))
                            Button(
                                onClick = { vm.restart { id -> if (id != conversationId) onSwitch(id) } },
                                enabled = !busy && state.otherUserId != null,
                                modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.touch),
                            ) {
                                Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("شروعِ دوبارهٔ گفتگو")
                            }
                        }
                        else -> FooterNote(conv.status.label)
                    }
                }
            }
        },
    ) { padding ->
        when {
            !state.loaded -> LoadingView(Modifier.padding(padding))
            conv == null -> EmptyView(Icons.Outlined.Forum, "این گفتگو در دسترس نیست", "ممکن است حذف شده باشد یا به آن دسترسی نداشته باشید.",
                action = "بازگشت", onAction = onBack, modifier = Modifier.padding(padding))
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(horizontal = Dimens.gutter, vertical = Dimens.s),
            ) {
                item(key = "notice") {
                    SafetyNote(
                        if (state.otherVerifiedProfessional) "${state.otherName} «متخصصِ تأییدشده» است. گفتگو جایگزینِ ویزیت، تشخیص یا درمانِ حرفه‌ای نیست."
                        else "پیام‌رسانی برای وضعیتِ اورژانسی یا تشخیصِ پزشکی نیست.",
                    )
                }
                if (state.messages.isEmpty()) item(key = "empty") {
                    Text(
                        if (conv.status == ConversationStatus.ACCEPTED) "هنوز پیامی نیست؛ اولین پیام را بفرستید." else "هنوز پیامی رد و بدل نشده است.",
                        style = MaterialTheme.typography.bodyMedium, color = muted(), textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = Dimens.xl),
                    )
                }
                val msgs = state.messages
                msgs.forEachIndexed { i, m ->
                    val prev = msgs.getOrNull(i - 1)
                    if (prev == null || !sameDay(prev.createdAt, m.createdAt)) {
                        item(key = "day_${m.id}") { DaySeparator(dayLabel(m.createdAt)) }
                    }
                    val mine = m.senderId == state.currentUserId
                    val groupedWithPrev = prev != null && prev.senderId == m.senderId && sameDay(prev.createdAt, m.createdAt) &&
                        m.createdAt - prev.createdAt < 5 * 60_000L
                    item(key = m.id) {
                        MessageBubble(
                            m, mine, Modifier.padding(top = if (groupedWithPrev) 2.dp else Dimens.s),
                            quoted = m.replyTo?.let { rid -> msgs.find { it.id == rid } },
                            quotedName = { q -> if (q.senderId == state.currentUserId) "شما" else state.otherName },
                            canAct = conv.status == ConversationStatus.ACCEPTED,
                            onReply = { replyTo = m; editing = null },
                            onCopy = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(m.body)) },
                            onEdit = { editing = m; replyTo = null; text = m.body },
                            onDelete = { confirmDelete = m },
                        )
                    }
                }
            }
        }
    }

    confirmDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("حذفِ پیام؟") },
            text = { Text("پیام برای هر دو طرف حذف می‌شود.") },
            confirmButton = { TextButton(onClick = { confirmDelete = null; vm.delete(m.id) }) { Text("حذف", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("انصراف") } },
        )
    }
    if (confirmEnd) {
        AlertDialog(
            onDismissRequest = { confirmEnd = false },
            title = { Text("پایانِ گفتگو؟") },
            text = { Text("پس از پایان، هیچ‌کدام از شما نمی‌توانید در این گفتگو پیام بفرستید. بعداً می‌توانید دوباره درخواستِ گفتگو بدهید.") },
            confirmButton = { TextButton(onClick = { confirmEnd = false; vm.end() }) { Text("پایان داده شود", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmEnd = false }) { Text("انصراف") } },
        )
    }
    if (confirmBlock) {
        AlertDialog(
            onDismissRequest = { confirmBlock = false },
            title = { Text("مسدودکردنِ ${state.otherName}؟") },
            text = { Text("این کاربر دیگر نمی‌تواند به شما پیام بدهد و گفتگو برای شما بسته می‌شود. هر زمان می‌توانید مسدودیت را بردارید.") },
            confirmButton = { TextButton(onClick = { confirmBlock = false; vm.blockOther() }) { Text("مسدود شود", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text("انصراف") } },
        )
    }
    if (showReport) {
        ReportDialog(onDismiss = { showReport = false }, onSubmit = { reason: ReportReason, note ->
            vm.report(reason, note); showReport = false
        })
    }
}

internal fun previewOf(m: Message): String = when {
    m.deleted -> "این پیام حذف شد"
    m.kind == "image" -> if (m.body.isNotBlank()) "تصویر: " + m.body else "تصویر"
    m.kind == "file" -> "فایل: " + (m.fileName ?: "")
    m.kind == "voice" -> "پیامِ صوتی"
    else -> m.body
}.take(90)

@Composable
private fun Composer(
    text: String, onText: (String) -> Unit, sending: Boolean,
    bar: Pair<String, String>?, onCloseBar: () -> Unit,
    recording: Boolean, recSec: Int,
    onAttachImage: () -> Unit, onAttachFile: () -> Unit, onMic: () -> Unit, onCancelRecording: () -> Unit,
    onSend: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (bar != null) Row(
            Modifier.fillMaxWidth().padding(start = Dimens.m, end = Dimens.xs, top = Dimens.xs)
                .clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(3.dp).height(34.dp).background(MaterialTheme.colorScheme.primary))
            Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 4.dp)) {
                Text(bar.first, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(bar.second, style = MaterialTheme.typography.bodySmall, color = muted(), maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            IconButton(onClick = onCloseBar) { Icon(Icons.Outlined.Close, "بستن") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Dimens.s, vertical = Dimens.s), verticalAlignment = Alignment.Bottom) {
            if (recording) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = Dimens.m), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.error))
                    Spacer(Modifier.width(8.dp))
                    Text("در حالِ ضبط " + durationFa(recSec), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onCancelRecording) { Text("لغو") }
                }
            } else {
                var attach by remember { mutableStateOf(false) }
                if (bar?.first != "ویرایشِ پیام") Box {
                    IconButton(onClick = { attach = true }, enabled = !sending, modifier = Modifier.padding(bottom = 4.dp)) { Icon(Icons.Outlined.AttachFile, "پیوست") }
                    DropdownMenu(expanded = attach, onDismissRequest = { attach = false }) {
                        DropdownMenuItem(text = { Text("تصویر") }, onClick = { attach = false; onAttachImage() })
                        DropdownMenuItem(text = { Text("فایل و سند") }, onClick = { attach = false; onAttachFile() })
                    }
                }
                OutlinedTextField(
                    value = text, onValueChange = onText,
                    placeholder = { Text("پیام بنویسید…") },
                    maxLines = 5,
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        unfocusedContainerColor = MaterialTheme.colorScheme.background,
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.width(Dimens.s))
            val voiceMode = text.isBlank() && bar?.first != "ویرایشِ پیام"
            FilledIconButton(
                onClick = if (voiceMode) onMic else onSend,
                enabled = !sending && (voiceMode || text.isNotBlank()),
                modifier = Modifier.padding(bottom = 4.dp).size(48.dp),
            ) {
                when {
                    sending -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    recording -> Icon(Icons.AutoMirrored.Filled.Send, "ارسالِ پیامِ صوتی")
                    voiceMode -> Icon(Icons.Outlined.Mic, "ضبطِ پیامِ صوتی")
                    bar?.first == "ویرایشِ پیام" -> Icon(Icons.Outlined.Check, "ذخیره")
                    else -> Icon(Icons.AutoMirrored.Filled.Send, "ارسال")
                }
            }
        }
    }
}

@Composable
private fun FooterNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = muted(), textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.gutter, vertical = Dimens.l))
}

@Composable
private fun SafetyNote(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = Dimens.xs).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = Dimens.m, vertical = Dimens.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Info, null, tint = Expert, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(Dimens.s))
        Text(text, style = MaterialTheme.typography.labelMedium, color = muted())
    }
}

@Composable
private fun DaySeparator(label: String) {
    Box(Modifier.fillMaxWidth().padding(top = Dimens.m, bottom = Dimens.xs), contentAlignment = Alignment.Center) {
        Text(
            label, style = MaterialTheme.typography.labelSmall, color = muted(),
            modifier = Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

/** Mine sits on the far (end) side in the primary container; theirs on the start side, white with a hairline.
 *  Long-press opens a plain text menu (WhatsApp-style): پاسخ · کپی · ویرایش · حذف — no forwarding. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: Message, isMine: Boolean, modifier: Modifier = Modifier,
    quoted: Message? = null, quotedName: (Message) -> String = { "" }, canAct: Boolean = true,
    onReply: () -> Unit = {}, onCopy: () -> Unit = {}, onEdit: () -> Unit = {}, onDelete: () -> Unit = {},
) {
    val shape = if (isMine) RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp)
    else RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp)
    var menu by remember { mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val editable = isMine && !message.deleted && message.kind != "voice" && System.currentTimeMillis() - message.createdAt < 24 * 3600_000L
    Row(modifier.fillMaxWidth(), horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start) {
        Box {
            Surface(
                color = if (isMine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                contentColor = if (isMine) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                shape = shape,
                border = if (isMine) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.widthIn(max = 300.dp).clip(shape).combinedClickable(
                    onClick = {},
                    onLongClick = { if (!message.deleted && canAct) { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true } },
                ),
            ) {
                Column(Modifier.padding(start = Dimens.m, end = Dimens.m, top = Dimens.s, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (quoted != null && !message.deleted) Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .06f)).padding(end = 8.dp),
                    ) {
                        Box(Modifier.width(3.dp).height(36.dp).background(MaterialTheme.colorScheme.primary))
                        Column(Modifier.padding(horizontal = 6.dp, vertical = 3.dp)) {
                            Text(quotedName(quoted), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(previewOf(quoted), style = MaterialTheme.typography.bodySmall, color = muted(), maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                    if (message.deleted) {
                        Text("این پیام حذف شد", style = MaterialTheme.typography.bodyMedium.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic), color = muted())
                    } else {
                        val fid = message.fileId
                        when {
                            message.kind == "image" && fid != null -> ImageBubble(fid)
                            message.kind == "file" && fid != null -> FileBubble(fid, message.fileName.orEmpty(), message.fileSize, message.mime ?: "application/octet-stream")
                            message.kind == "voice" && fid != null -> VoiceBubble(fid, message.durationSec, MaterialTheme.colorScheme.primary)
                        }
                        if (message.body.isNotBlank()) Text(message.body, style = MaterialTheme.typography.bodyLarge)
                    }
                    Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                        if (message.editedAt != null && !message.deleted) Text("ویرایش‌شده  ", style = MaterialTheme.typography.labelSmall, color = muted())
                        Text(clockFa(message.createdAt), style = MaterialTheme.typography.labelSmall, color = muted())
                    }
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("پاسخ") }, onClick = { menu = false; onReply() })
                if (message.body.isNotBlank()) DropdownMenuItem(text = { Text("کپی") }, onClick = { menu = false; onCopy() })
                if (editable) DropdownMenuItem(text = { Text("ویرایش") }, onClick = { menu = false; onEdit() })
                if (isMine) DropdownMenuItem(text = { Text("حذف", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}
