package tv.enktel.app.ui.ds

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text

/**
 * One control in the player's bottom row: a round button with its name under
 * it.
 *
 * The players' control strips were rows of text buttons ("▤ Browse app",
 * "☰ Channels", "EPG", "● Record", "☆", "Quality", "Audio", "Subs", "Aspect",
 * "⧉ PiP", "Cast", "⋯ More") that scrolled sideways on a phone, so half of
 * them were off the screen and the ones that were on it looked alike. EnkTel 2
 * shows six at most, as icons a thumb can hit, each named in words, and puts
 * the rest behind More.
 */
@Composable
fun PlayerAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    activeColor: Color = tv.enktel.app.ui.theme.EnktelBlue,
) {
    Column(
        modifier.widthIn(min = 60.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
    ) {
        EnkIconButton(
            icon,
            contentDescription = label,
            onClick = onClick,
            size = 48.dp,
            tint = if (active) Color.White else Color.White,
            container = if (active) activeColor else Color.White.copy(alpha = 0.14f),
        )
        Spacer(Modifier.height(5.dp))
        Text(
            label,
            color = Color.White.copy(alpha = 0.86f),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
