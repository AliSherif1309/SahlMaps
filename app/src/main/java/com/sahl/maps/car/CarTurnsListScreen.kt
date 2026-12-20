package com.sahl.maps.car

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.ui.Formatters

/**
 * Driving-safe upcoming turn-by-turn steps list for Android Auto.
 */
class CarTurnsListScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val st = app.navEngine.state.value
        val route = st.route
        val maxItems = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6).coerceIn(1, 6)

        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.car_no_turns))

        val steps = route?.steps.orEmpty()
        val startIdx = st.currentStepIndex.coerceIn(0, steps.size)
        val remainingSteps = if (startIdx < steps.size) steps.subList(startIdx, steps.size) else emptyList()
        val baseOffset = steps.getOrNull(startIdx)?.routeOffsetMeters ?: 0

        remainingSteps.take(maxItems).forEachIndexed { idx, step ->
            val title = Formatters.formatStepInstruction(carContext, step)
                .ifBlank { carContext.getString(R.string.car_navigate_title) }
            val distM = if (idx == 0) {
                st.distanceToNextStepMeters
            } else {
                (step.routeOffsetMeters - baseOffset + st.distanceToNextStepMeters).coerceAtLeast(0)
            }
            val sub = SpannableStringBuilder(" ")
            sub.setSpan(
                DistanceSpan.create(CarNavModelMapper.toCarDistance(distM)),
                0,
                1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            if (step.street.isNotBlank()) {
                sub.append(" · ").append(step.street)
            }
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(title)
                    .addText(sub)
                    .setImage(CarIconCache.get(carContext, Formatters.maneuverIconRes(step.maneuver)))
                    .build()
            )
        }

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.turns_list_action))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}
