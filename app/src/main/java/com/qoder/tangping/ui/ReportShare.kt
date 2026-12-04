package com.qoder.tangping.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File

/** 生成好的一张报表：图片本体用来预览，文件用来分享 */
data class ReportPng(val bitmap: Bitmap, val file: File)

/**
 * 分享前先把图片给用户看一眼（v2.7）：发出去的东西不能自己都没核对过，
 * 尤其是「隐藏金额」开着的时候要确认里面真的只有百分比。
 */
@Composable
fun ReportShareDialog(
    png: ReportPng?,
    error: String?,
    masked: Boolean,
    onShare: () -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.padding(18.dp).fillMaxWidth()
                .clip(RoundedCornerShape(24.dp)).background(scheme.surface)
                .border(1.dp, scheme.outlineVariant, RoundedCornerShape(24.dp))
                .padding(vertical = 18.dp)
        ) {
            Column(Modifier.padding(horizontal = 22.dp)) {
                Text("分享报表图片", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (masked) "金额已隐藏，图片里只保留百分比" else "图片包含具体金额，确认后再发出去",
                    fontSize = 12.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                when {
                    png != null -> Image(
                        bitmap = png.bitmap.asImageBitmap(),
                        contentDescription = "躺平报表预览",
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, scheme.outlineVariant, RoundedCornerShape(14.dp)),
                        contentScale = ContentScale.FillWidth
                    )
                    error != null -> Text(
                        error, fontSize = 13.sp, lineHeight = 20.sp, color = appColors.negative,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                    else -> Text(
                        "正在生成图片…", fontSize = 13.sp, color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 32.dp)
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { LinkText("关闭", onDismiss) }
                Box(Modifier.weight(1.4f)) {
                    PrimaryButton(if (png == null) "生成中…" else "分享图片", onShare, enabled = png != null)
                }
            }
        }
    }
}