package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import dev.lelonio.square.windows.AppResources

@Composable
fun stringResource(id: Int): String = AppResources.string(id)

@Composable
fun stringResource(id: Int, vararg formatArgs: Any): String = AppResources.string(id, *formatArgs)

@Composable
fun pluralStringResource(id: Int, count: Int): String = AppResources.plural(id, count)

@Composable
fun pluralStringResource(id: Int, count: Int, vararg formatArgs: Any): String = AppResources.plural(id, count, *formatArgs)
