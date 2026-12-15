package com.sahl.maps.car

import android.app.Application
import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarTemplatesSafetyTest {

    private val noopSearchCallback = object : SearchTemplate.SearchCallback {
        override fun onSearchTextChanged(searchText: String) = Unit
        override fun onSearchSubmitted(searchText: String) = Unit
    }

    private fun samplePlace(id: String, name: String = "Place $id", address: String = "Doha") =
        PlaceResult(id = id, name = name, address = address, point = GeoPoint(25.2854, 51.5310))

    private fun sampleShortcut(id: String, title: String = "Title $id", subtitle: String = "Addr $id") =
        CarSearchScreen.ShortcutItem(title = title, subtitle = subtitle, place = samplePlace(id, title, subtitle))

    private fun sampleRoutePlan(id: String, seconds: Int, meters: Int, steps: List<NavStep> = emptyList()): RoutePlan =
        RoutePlan(
            destination = samplePlace(id, name = "Dest $id"),
            points = listOf(GeoPoint(25.28, 51.53), GeoPoint(25.29, 51.54)),
            steps = steps,
            trafficSections = emptyList(),
            lengthMeters = meters,
            travelTimeSeconds = seconds,
            trafficDelaySeconds = 0
        )

    @Test
    fun searchTemplate_initialIdleWithShortcuts_buildsListWithoutLoading() {
        val shortcuts = listOf(sampleShortcut("1"), sampleShortcut("2"))
        val template = CarSearchScreen.buildSearchTemplate(
            results = shortcuts,
            isLoading = false,
            searchHint = "Search destination",
            noItemsMessage = "No results",
            fallbackTitle = "Search",
            searchCallback = noopSearchCallback,
            onItemClick = {}
        )

        assertFalse(template.isLoading)
        val itemList = template.itemList
        assertNotNull(itemList)
        assertEquals(2, itemList!!.items.size)
    }

    @Test
    fun searchTemplate_activelySearchingWithNoResults_setsLoadingAndOmitsItemList() {
        val template = CarSearchScreen.buildSearchTemplate(
            results = emptyList(),
            isLoading = true,
            searchHint = "Search destination",
            noItemsMessage = "No results",
            fallbackTitle = "Search",
            searchCallback = noopSearchCallback,
            onItemClick = {}
        )

        assertTrue(template.isLoading)
        assertNull(template.itemList)
    }

    @Test
    fun searchTemplate_activelySearchingWithExistingResults_clearsLoadingAndShowsList() {
        val existing = listOf(sampleShortcut("1"))
        val template = CarSearchScreen.buildSearchTemplate(
            results = existing,
            isLoading = true,
            searchHint = "Search destination",
            noItemsMessage = "No results",
            fallbackTitle = "Search",
            searchCallback = noopSearchCallback,
            onItemClick = {}
        )

        assertFalse(template.isLoading)
        val itemList = template.itemList
        assertNotNull(itemList)
        assertEquals(1, itemList!!.items.size)
    }

    @Test
    fun searchTemplate_coordinateQueryWhileSearching_clearsLoadingAndShowsPinnedCoordinate() {
        val pinnedCoord = listOf(
            sampleShortcut("coord", title = "Exact coordinates", subtitle = "25.28540, 51.53100")
        )
        val template = CarSearchScreen.buildSearchTemplate(
            results = pinnedCoord,
            isLoading = true,
            searchHint = "Search destination",
            noItemsMessage = "No results",
            fallbackTitle = "Search",
            searchCallback = noopSearchCallback,
            onItemClick = {}
        )

        assertFalse(template.isLoading)
        val itemList = template.itemList
        assertNotNull(itemList)
        assertEquals(1, itemList!!.items.size)
    }

    @Test
    fun searchTemplate_resultsPopulated_capsToMaxSixItems() {
        val many = (1..10).map { sampleShortcut(it.toString()) }
        val template = CarSearchScreen.buildSearchTemplate(
            results = many,
            isLoading = false,
            searchHint = "Search destination",
            noItemsMessage = "No results",
            fallbackTitle = "Search",
            searchCallback = noopSearchCallback,
            onItemClick = {}
        )

        assertFalse(template.isLoading)
        val itemList = template.itemList
        assertNotNull(itemList)
        assertEquals(CarSearchScreen.MAX_ITEMS, itemList!!.items.size)
    }

    @Test
    fun searchTemplate_emptyResultsNotLoading_buildsEmptyItemList() {
        val template = CarSearchScreen.buildSearchTemplate(
            results = emptyList(),
            isLoading = false,
            searchHint = "Search destination",
            noItemsMessage = "No results",
            fallbackTitle = "Search",
            searchCallback = noopSearchCallback,
            onItemClick = {}
        )

        assertFalse(template.isLoading)
        val itemList = template.itemList
        assertNotNull(itemList)
        assertTrue(itemList!!.items.isEmpty())
    }

    @Test
    fun searchTemplate_blankTitleAndSubtitle_usesFallbackTitleSafely() {
        val blankItem = listOf(sampleShortcut("blank", title = "   ", subtitle = ""))
        val template = CarSearchScreen.buildSearchTemplate(
            results = blankItem,
            isLoading = false,
            searchHint = "Search destination",
            noItemsMessage = "No results",
            fallbackTitle = "Search",
            searchCallback = noopSearchCallback,
            onItemClick = {}
        )

        assertFalse(template.isLoading)
        assertNotNull(template.itemList)
        assertEquals(1, template.itemList!!.items.size)
    }

    @Test
    fun routePreviewTemplate_emptyAlternatives_setsLoadingAndOmitsItemList() {
        val state = NavState(mode = NavMode.PREVIEW, alternatives = emptyList())
        val template = CarRoutePreviewScreen.buildRoutePreviewTemplate(
            state = state,
            fallbackTitle = "Navigate",
            navigateActionTitle = "Start",
            onSelectRoute = {},
            onStartNavigation = {},
            rowBuilderFactory = { idx, _, _ -> Row.Builder().setTitle("Route $idx").build() }
        )

        assertTrue(template.isLoading)
        assertNull(template.itemList)
    }

    @Test
    fun routePreviewTemplate_populatedAlternatives_capsAtThreeAndClampsSelection() {
        val routes = listOf(
            sampleRoutePlan("1", seconds = 600, meters = 5000),
            sampleRoutePlan("2", seconds = 720, meters = 5400),
            sampleRoutePlan("3", seconds = 840, meters = 6000),
            sampleRoutePlan("4", seconds = 900, meters = 6500)
        )
        val state = NavState(
            mode = NavMode.PREVIEW,
            route = routes.first().copy(destination = samplePlace("1", name = "   ")),
            alternatives = routes,
            selectedRouteIndex = 99
        )

        val template = CarRoutePreviewScreen.buildRoutePreviewTemplate(
            state = state,
            fallbackTitle = "Navigate",
            navigateActionTitle = "Start",
            onSelectRoute = {},
            onStartNavigation = {},
            rowBuilderFactory = { _, plan, _ ->
                val title = SpannableString(" ").apply {
                    setSpan(DurationSpan.create(plan.travelTimeSeconds.toLong()), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                Row.Builder().setTitle(title).build()
            }
        )

        assertFalse(template.isLoading)
        val itemList = template.itemList
        assertNotNull(itemList)
        assertEquals(CarRoutePreviewScreen.MAX_ROUTES, itemList!!.items.size)
        assertEquals(2, itemList.selectedIndex)
    }

    @Test
    fun routingInfo_rerouting_setsLoadingWithoutCurrentStep() {
        val step = NavStep(
            point = GeoPoint(25.28, 51.53),
            routeOffsetMeters = 0,
            maneuver = ManeuverKind.TURN_RIGHT,
            instruction = "Turn right",
            street = "Corniche St"
        )
        val state = NavState(
            mode = NavMode.NAVIGATING,
            isRerouting = true,
            route = sampleRoutePlan("1", seconds = 300, meters = 1500, steps = listOf(step)),
            currentStepIndex = 0
        )

        val info = CarNavigationScreen.buildRoutingInfo(state, fallbackTitle = "Navigate")
        assertTrue(info.isLoading)
        assertNull(info.currentStep)
    }

    @Test
    fun routingInfo_activeStepWithBlankInstructionAndEmptyLanes_buildsSafely() {
        val current = NavStep(
            point = GeoPoint(25.28, 51.53),
            routeOffsetMeters = 0,
            maneuver = ManeuverKind.STRAIGHT,
            instruction = "  ",
            street = "",
            lanes = listOf(LaneHint(directions = emptyList(), recommended = true))
        )
        val next = NavStep(
            point = GeoPoint(25.29, 51.54),
            routeOffsetMeters = 100,
            maneuver = ManeuverKind.TURN_LEFT,
            instruction = "Turn left",
            street = "Al Sadd St"
        )
        val state = NavState(
            mode = NavMode.NAVIGATING,
            isRerouting = false,
            route = sampleRoutePlan("1", seconds = 300, meters = 1500, steps = listOf(current, next)),
            currentStepIndex = 0,
            distanceToNextStepMeters = -50
        )

        val info = CarNavigationScreen.buildRoutingInfo(state, fallbackTitle = "Navigate")
        assertFalse(info.isLoading)
        assertNotNull(info.currentStep)
        assertNotNull(info.nextStep)
    }

    @Test
    fun searchTemplate_respectsTighterMaxItemsLimit() {
        val many = (1..10).map { sampleShortcut(it.toString()) }
        val template = CarSearchScreen.buildSearchTemplate(
            results = many,
            isLoading = false,
            searchHint = "Search destination",
            noItemsMessage = "No results",
            fallbackTitle = "Search",
            searchCallback = noopSearchCallback,
            onItemClick = {},
            maxItems = 3
        )
        assertEquals(3, template.itemList!!.items.size)
    }

    @Test
    fun formatShortcutSubtitle_combinesDistanceAndAddressCleanly() {
        assertEquals("2.4 km \u00b7 Al Corniche", CarSearchScreen.formatShortcutSubtitle("2.4 km", "Al Corniche"))
        assertEquals("2.4 km", CarSearchScreen.formatShortcutSubtitle("2.4 km", "  "))
        assertEquals("Al Corniche", CarSearchScreen.formatShortcutSubtitle(null, "Al Corniche"))
        assertEquals("", CarSearchScreen.formatShortcutSubtitle(" ", ""))
    }
}
