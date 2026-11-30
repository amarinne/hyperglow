package com.eza.hyperglow.logging

import android.os.Process
import android.os.UserHandle

internal fun currentProcessUserId(): Int =
    UserHandle.getUserHandleForUid(Process.myUid()).hashCode()
