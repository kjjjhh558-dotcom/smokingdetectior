package com.yourdomain.smokingdetector

import androidx.lifecycle.MutableLiveData

object EventBus {

    // (기존 LiveData)
    val logUpdate = MutableLiveData<String>()
    val sessionConfirmed = MutableLiveData<Int>()
    val progressUpdate = MutableLiveData<Pair<Int, Int>>()
    val collectionTimerUpdate = MutableLiveData<Int>()

    // --- ⬇️ 추가: 쿨다운 해제 요청 채널 ⬇️ ---
    /**
     * MainActivity가 Service에 쿨다운 해제를 요청할 때 사용. (값은 true)
     */
    val cooldownResetRequest = MutableLiveData<Boolean>()
    // --- ⬆️ 추가 완료 ⬆️ ---
}