/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.settings.UpdateSettings
import org.json.JSONObject

/** The fleet's `/config` values: free-form ones, plus the real settings it may change ([OtaWaitConfig.FLEET_KEY]). */
internal object FleetConfigValues {
  fun set(context: Context, key: String, value: String) {
    // Through the registry, so an open Settings page shows the change.
    if (key == OtaWaitConfig.FLEET_KEY) UpdateSettings.domain.apply(context, JSONObject().put(UpdateSettings.WAIT_DAYS, value))
    else FleetConfig.setValue(context, key, value)
  }

  fun values(context: Context): Map<String, String> =
      FleetConfig.allValues(context) + (OtaWaitConfig.FLEET_KEY to OtaWaitConfig.load(context).days.toString())
}
