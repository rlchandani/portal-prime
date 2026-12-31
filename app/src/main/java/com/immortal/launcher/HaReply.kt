/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What became of a request. [LOST]: no reply, or a server error; it may well have been carried out. */
internal enum class HaReply { DONE, REFUSED, LOST }
