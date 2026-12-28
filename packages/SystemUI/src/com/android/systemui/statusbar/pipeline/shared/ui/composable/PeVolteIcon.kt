/*
 * Copyright (C) 2026 PixelExperience-Reborn
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.statusbar.pipeline.shared.ui.composable

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.common.ui.compose.load
import com.android.systemui.res.R

/**
 * PE: the IMS voice icon of the status bar, "Vo" over "LTE" or "NR". The tint keeps the alpha of
 * each path, so its translucent lower half follows the color of the icons next to it on dark and
 * light backgrounds alike.
 */
@Composable
fun PeVolteIcon(icon: Icon.Resource, color: Color, modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(icon.resId),
        contentDescription = icon.contentDescription?.load(),
        modifier = modifier.height(dimensionResource(R.dimen.pe_status_bar_volte_height)),
        colorFilter = ColorFilter.tint(color, BlendMode.SrcIn),
        contentScale = ContentScale.FillHeight,
    )
}
