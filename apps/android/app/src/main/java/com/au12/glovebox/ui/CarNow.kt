package com.au12.glovebox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.canary.CarNow
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CanaryLinkService

/** The car this phone is in, or was in last, kept current. */
@Composable
fun rememberCarNow(): CarNow {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val carried by Carrier.store(ctx).flow.collectAsStateWithLifecycle()
    val link by CanaryLinkService.state.collectAsStateWithLifecycle()
    val live by LiveStatus.flow.collectAsStateWithLifecycle()
    return remember(s, data, carried, link, live) { CarNow.of(s, data, carried, link, live) }
}
