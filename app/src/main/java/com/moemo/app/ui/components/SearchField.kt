package com.moemo.app.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The height the home screen's search field stands at: the 48dp minimum touch target, which is the
 * shortest a field of this style can be and still be comfortable to hit.
 */
val SEARCH_FIELD_HEIGHT = 48.dp

/**
 * The height the floating window's search field stands at. Below the 48dp minimum on purpose: the
 * window itself can be as small as 240dp tall, and there the field's height is space the sticker
 * wall needs. The window is also the one place the finger is already aiming at a specific target.
 */
val COMPACT_SEARCH_FIELD_HEIGHT = 38.dp

/**
 * Glyph sizes, a touch under M3's 24dp so they sit right in a field shorter than the 56dp M3
 * reserves. The clear button's own target is the full 48dp it needs.
 */
private val SEARCH_ICON = 20.dp
private val CLEAR_ICON = 18.dp
private val CLEAR_TOUCH_WIDTH = 48.dp

/**
 * The app's one-line search field, as tall as [height] and no taller.
 *
 * M3 pins its text fields and search bar to 56dp and offers no knob for less — the inner padding
 * alone fills that height — while the floating window needs a shorter field than a full screen
 * does. So this is a [BasicTextField] wearing its own decoration: the same rounded ends, the same
 * leading glyph, the same IME action, but a height the caller chooses. Both search boxes in the app
 * come through here, so a search field is never one height on one screen and another elsewhere.
 *
 * The whole field belongs to the text field, so a tap anywhere in it — the padding, the glyph —
 * puts the caret in; the clear button is the one part that takes the tap for itself.
 */
@Composable
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "搜索表情",
    height: Dp = SEARCH_FIELD_HEIGHT,
    onFocusChanged: ((Boolean) -> Unit)? = null,
) {
    val shape = remember(height) { RoundedCornerShape(height / 2) }
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant

    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge
            .copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = modifier
            .fillMaxWidth()
            // Minimum rather than fixed: 48dp is the touch target, not a cap. The app's own text
            // scale can push the line height past it, and a fixed height would clip the field.
            .heightIn(min = height)
            .onFocusChanged { onFocusChanged?.invoke(it.isFocused) },
        decorationBox = { inner ->
            Row(
                // Fill the width, but take the height from the field's own minimum and the line it
                // holds. Filling the height here would hand the field whatever room the caller has
                // left: on the home screen that is the whole grid, so the search box grew to the
                // size of the library and pushed the stickers off the screen.
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = height)
                    .clip(shape)
                    .border(1.dp, MaterialTheme.colorScheme.outline, shape)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = secondary,
                    modifier = Modifier.size(SEARCH_ICON),
                )
                Spacer(Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
                if (query.isNotEmpty()) {
                    // A clickable node merges its children, so the glyph's description is what the
                    // clear action announces itself as.
                    Box(
                        // The touch target is the field's own height, not the parent's: a
                        // fillMaxHeight() here would stretch the field the same way the row above
                        // used to.
                        modifier = Modifier
                            .heightIn(min = height)
                            .width(CLEAR_TOUCH_WIDTH)
                            .clickable(role = Role.Button) { onQueryChange("") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "清除",
                            tint = secondary,
                            modifier = Modifier.size(CLEAR_ICON),
                        )
                    }
                }
            }
        },
    )
}
