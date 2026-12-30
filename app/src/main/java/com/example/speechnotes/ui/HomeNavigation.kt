package com.example.speechnotes.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R
import kotlinx.coroutines.launch

@Composable
internal fun HomeNavigation(
    onTranslate: () -> Unit,
    onModels: () -> Unit,
    onSettings: () -> Unit,
    content: @Composable ((() -> Unit)?) -> Unit,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val destinations = listOf(
        Triple(R.string.mt_notes, R.drawable.ic_list_24, {}),
        Triple(R.string.mt_title, R.drawable.ic_translate_24, onTranslate),
        Triple(R.string.models_title, R.drawable.ic_save_alt_24, onModels),
        Triple(R.string.settings_title, R.drawable.ic_settings_24, onSettings),
    )
    val menu: @Composable () -> Unit = {
        Column(Modifier.width(280.dp).padding(12.dp)) {
            Text(stringResource(R.string.mt_menu), Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
            destinations.forEach { (title, icon, action) ->
                NavigationDrawerItem(
                    label = { Text(stringResource(title)) },
                    icon = { Icon(painterResource(icon), null) },
                    selected = title == R.string.mt_notes,
                    onClick = {
                        scope.launch { drawer.close() }
                        action()
                    },
                )
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 840.dp) {
            PermanentNavigationDrawer(drawerContent = {
                PermanentDrawerSheet(Modifier.width(280.dp), windowInsets = WindowInsets(0)) { menu() }
            }) { content(null) }
        } else {
            ModalNavigationDrawer(drawerState = drawer, drawerContent = {
                ModalDrawerSheet(windowInsets = WindowInsets(0)) { menu() }
            }) { content { scope.launch { drawer.open() } } }
        }
    }
}
