package org.lizardapps.sat.ui

import android.os.Bundle
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.SatelliteAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.MutableStateFlow
import org.lizardapps.sat.PassRequest
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.Selection
import org.lizardapps.sat.core.Pass

private enum class Tab(val route: String, @StringRes val label: Int, val icon: ImageVector) {
    GLOBE("globe", R.string.tab_globe, Icons.Outlined.Public),
    PASSES("passes", R.string.tab_passes, Icons.Outlined.Schedule),
    SKY("sky", R.string.tab_sky, Icons.Outlined.Radar),
    SATELLITES("satellites", R.string.tab_satellites, Icons.Outlined.SatelliteAlt),
    MORE("more", R.string.tab_more, Icons.Outlined.MoreHoriz),
}

/** Where the screens can go. They receive this and nothing else of the navigation. */
class Nav(private val controller: NavHostController) {
    fun back() { controller.popBackStack() }
    fun globe() = tab("globe")
    fun passes() = tab("passes")
    fun sky() = tab("sky")
    fun satellite(noradId: Int) = controller.navigate("satellite/$noradId")
    /** The pass is calculated again from its satellite and TCA. */
    fun pass(noradId: Int, tcaMs: Long) = controller.navigate("pass/$noradId/$tcaMs")
    fun pass(pass: Pass) = pass(pass.noradId, pass.tcaMs)
    fun control(noradId: Int?) = controller.navigate("control/${noradId ?: 0}")
    fun sources() = controller.navigate("sources")
    fun settings() = controller.navigate("settings")
    fun station() = controller.navigate("station")
    /** Back from the globe to the form of a station, with the page it is opened from under it. */
    internal fun stationForm() {
        tab("more")
        station()
    }
    /** Shows a satellite in the globe, now or just before a pass. */
    fun showInGlobe(noradId: Int, pass: Pass? = null) {
        if (pass != null) Clock.set(pass.aosMs - 30_000, 1.0)
        Selection.focus(noradId, pass?.let { it.aosMs..it.losMs })
        globe()
    }

    /** From a page of the same tab it goes back to the first one; from another tab, to where it was. */
    internal fun tab(route: String) {
        if (controller.popBackStack(route, false)) return
        controller.navigate(route) {
            popUpTo(controller.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
}

@Composable
fun MainScreen(request: MutableStateFlow<PassRequest?>) = SatTheme {
    val controller = rememberNavController()
    val nav = remember(controller) { Nav(controller) }
    val wanted by request.collectAsStateWithLifecycle()
    LaunchedEffect(wanted) {
        wanted?.let { nav.pass(it.noradId, it.tcaMs) }
        request.value = null
    }
    KeepScreenOn()
    val context = LocalContext.current
    var welcome by rememberSaveable { mutableStateOf(welcomeNeeded(context)) }
    val route = controller.currentBackStackEntryAsState().value?.destination?.route ?: Tab.GLOBE.route
    // The pages opened from a tab belong to it.
    var current by rememberSaveable { mutableStateOf(Tab.GLOBE.route) }
    if (Tab.entries.any { it.route == route }) current = route
    Scaffold(
        bottomBar = {
            NavigationBar {
                for (tab in Tab.entries) NavigationBarItem(
                    selected = current == tab.route,
                    onClick = { nav.tab(tab.route) },
                    icon = { Icon(tab.icon, null) },
                    label = { Text(stringResource(tab.label), maxLines = 1) },
                )
            }
        },
    ) { inner ->
        val bottom = PaddingValues(bottom = inner.calculateBottomPadding())       // the top belongs to each screen: the globe goes under the status bar
        Box(Modifier.fillMaxSize().padding(bottom).consumeWindowInsets(bottom)) {
            // The globe takes seconds to load: it stays under the other screens, paused.
            GlobeScreen(nav, visible = route == Tab.GLOBE.route)
            NavHost(controller, startDestination = Tab.GLOBE.route, modifier = Modifier.fillMaxSize()) {
                composable(Tab.GLOBE.route) {}
                screen(Tab.PASSES.route) { PassesScreen(nav) }
                screen(Tab.SKY.route) { SkyScreen(nav) }
                screen(Tab.SATELLITES.route) { SatellitesScreen(nav) }
                screen(Tab.MORE.route) { MoreScreen(nav) }
                screen("satellite/{id}") { SatelliteScreen(nav, it.getString("id")!!.toInt()) }
                screen("pass/{id}/{tca}") { PassScreen(nav, it.getString("id")!!.toInt(), it.getString("tca")!!.toLong()) }
                screen("control/{id}") { ControlScreen(nav, it.getString("id")!!.toInt().takeIf { id -> id > 0 }) }
                screen("sources") { SourcesScreen(nav) }
                screen("settings") { SettingsScreen(nav) }
                screen("station") { StationScreen(nav) }
            }
        }
    }
    val placing by PlaceOnMap.asking.collectAsStateWithLifecycle()
    if (welcome && placing == null) Welcome(onMap = nav::globe) { welcome = false }
}

private fun androidx.navigation.NavGraphBuilder.screen(route: String, content: @Composable (Bundle) -> Unit) =
    composable(route) { entry -> Surface(Modifier.fillMaxSize()) { content(entry.arguments ?: Bundle()) } }
