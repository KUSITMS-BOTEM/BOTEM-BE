package com.botem.domain.funding.repository.projection

interface GuestPasswordCandidate {
    val id: Long
    val guestPasswordHash: String?
}
