package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter

/** The app's own drawables by their Android ids; Compose for desktop reads their XML. */
@Composable
fun painterResource(id: Int): Painter = painterResource("drawable/${dev.lelonio.square.windows.AppResources.entry(id)}.xml")
