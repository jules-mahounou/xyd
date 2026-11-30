package tech.xydhub.xyd.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject
import tech.xydhub.xyd.data.Supabase

/**
 * « Inviter des amis » (réglages) : mon code, partage, et le bonus obtenu.
 * Le bonus est validé à la main par l'administrateur, et ne vaut que pour les vidéos des stockages gratuits.
 */
@Composable
fun InviteCard() {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<JSONObject?>(null) }
    var code by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { info = runCatching { Supabase.myReferral() }.getOrNull() }
    val r = info ?: return

    val myCode = r.optString("code")
    val bonus = r.optInt("bonus_minutes")
    val max = r.optInt("max_minutes", 120).coerceAtLeast(1)
    val per = r.optInt("per_friend", 30)
    val link = "https://xydhub.tech/?invite=$myCode"

    Column(
        Modifier.fillMaxWidth()
            .background(Brush.linearGradient(listOf(Color(0x332F5BFF), Color(0x0DFFFFFF))), RoundedCornerShape(16.dp))
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Invite tes amis, regarde plus", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Xyd.Text)
        Text(
            "Chaque ami inscrit avec ton code et actif peut te rapporter +${fmtMin(per)} de vidéo par jour " +
                "(jusqu'à +${fmtMin(max)}), sur les vidéos à téléchargement gratuit. Les bonus sont vérifiés et validés par l'équipe xyd.",
            color = Xyd.Muted, fontSize = 12.sp, lineHeight = 16.sp,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                myCode, fontFamily = FontFamily.Monospace, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Xyd.Text,
                letterSpacing = 3.sp, modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { clip.setText(AnnotatedString(myCode)); msg = "Code copié" }, shape = RoundedCornerShape(10.dp)) {
                Text("Copier", color = Xyd.Grey)
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = {
                val text = "Rejoins-moi sur xyd 🎬 Films et séries à télécharger. À l'inscription, mets mon code : $myCode\n$link"
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Inviter"))
            }, shape = RoundedCornerShape(10.dp)) { Text("Partager", color = Xyd.Grey) }
        }
        LinearProgressIndicator(
            progress = { (bonus.toFloat() / max).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(6.dp),
            color = Color(0xFF2F5BFF), trackColor = Color.White.copy(alpha = 0.1f),
        )
        Text(
            "${r.optInt("invited")} invité(s) · ${r.optInt("granted")} validé(s) · bonus actuel : +${fmtMin(bonus)} / jour",
            color = Xyd.Muted, fontSize = 12.sp,
        )

        // Saisie du code de son propre parrain (premiers jours après l'inscription).
        if (r.optBoolean("can_claim")) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = code, onValueChange = { code = it.uppercase().filter { c -> c.isLetterOrDigit() }.take(8) },
                    label = { Text("Code de ton parrain") }, singleLine = true, modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Xyd.Grey, unfocusedBorderColor = Xyd.Line, focusedLabelColor = Xyd.Grey),
                )
                Spacer(Modifier.width(8.dp))
                OutlinedButton(enabled = code.length >= 4 && !busy, shape = RoundedCornerShape(10.dp), onClick = {
                    busy = true
                    scope.launch {
                        msg = try { "Parrain enregistré : " + Supabase.claimReferral(code) } catch (e: Exception) { e.message ?: "Erreur" }
                        info = runCatching { Supabase.myReferral() }.getOrNull() ?: info
                        busy = false
                    }
                }) { Text("Valider", color = Xyd.Grey) }
            }
        }
        msg?.let { Text(it, color = Xyd.Grey, fontSize = 12.sp) }
    }
}

private fun fmtMin(m: Int): String = when {
    m >= 60 && m % 60 == 0 -> "${m / 60} h"
    m >= 60 -> "${m / 60} h ${m % 60}"
    else -> "$m min"
}
