package com.lpu.finditcampus.domain.model

data class CampusLocation(
    val campusLocationId: String = "",
    val name: String = "",
    val area: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null
) {
    companion object {
        val predefinedList = listOf(
            CampusLocation("loc_academic", "Academic Blocks (Block 25 to 38)", "Academic"),
            CampusLocation("loc_library", "Central Library (Block 13)", "Library"),
            CampusLocation("loc_hostel_bh", "Boys Hostels (BH-1 to BH-7)", "Hostels"),
            CampusLocation("loc_hostel_gh", "Girls Hostels (GH-1 to GH-6)", "Hostels"),
            CampusLocation("loc_food_court", "UniMall / Food Courts", "Dining"),
            CampusLocation("loc_sports", "Indoor Sports Complex / Stadium", "Sports"),
            CampusLocation("loc_parking", "Main Gate & Parking Lots", "Parking"),
            CampusLocation("loc_other", "Other Campus Area", "Other")
        )
    }
}

object CampusLocations {
    val predefined: List<CampusLocation> get() = CampusLocation.predefinedList
}

