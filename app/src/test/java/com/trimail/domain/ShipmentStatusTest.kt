package com.trimail.domain

import com.trimail.domain.classify.PackageBillExtractor
import com.trimail.domain.classify.ShipmentStatus
import com.trimail.domain.model.PackageStatus
import com.trimail.domain.model.TrackingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShipmentStatusTest {
    @Test fun uspsExpected() {
        val i = ShipmentStatus.read(
            "USPS® Expected Delivery on Thursday, November 19, 2026 Between 12:45pm and 2:45pm 9361289719470551049796", "",
        )
        assertEquals(PackageStatus.IN_TRANSIT, i.status)
        assertEquals("Thursday, November 19", i.eta)
    }

    @Test fun deliveredWithPlace() {
        val i = ShipmentStatus.read(
            "USPS® Item Delivered, Front Door/Porch 9361289719470551049796",
            "Your item was delivered at the front door or porch at 1:12 pm on November 19, 2026 in DENVER, CO 80202.",
        )
        assertEquals(PackageStatus.DELIVERED, i.status)
        assertEquals("Front door · Denver, CO", i.location)
        assertNull(i.eta)
    }

    @Test fun outForDelivery() = assertEquals(PackageStatus.OUT_FOR_DELIVERY, ShipmentStatus.read("Your package is out for delivery", "").status)
    @Test fun onTheMove() = assertEquals(PackageStatus.IN_TRANSIT, ShipmentStatus.read("Your dbrand order is on the move", "").status)
    @Test fun readyToShip() = assertEquals(PackageStatus.LABEL_CREATED, ShipmentStatus.read("Your order is ready to ship", "").status)
    @Test fun exception() = assertEquals(PackageStatus.EXCEPTION, ShipmentStatus.read("Delivery exception", "We were unable to deliver your package.").status)
    @Test fun willBeDeliveredIsNotDelivered() =
        assertEquals(PackageStatus.IN_TRANSIT, ShipmentStatus.read("Shipped!", "Your package will be delivered by Tuesday.").status)

    @Test fun inTransitLocation() {
        val i = ShipmentStatus.read("Shipment update", "In transit: Departed FedEx location MEMPHIS, TN 38118 on Nov 27.")
        assertEquals(PackageStatus.IN_TRANSIT, i.status)
        assertEquals("Memphis, TN", i.location)
    }

    @Test fun encodingRoundTrip() {
        val t = TrackingInfo("USPS", "9361289719470551049796", "https://x", PackageStatus.DELIVERED, "Front door · Denver, CO", null)
        assertEquals(listOf(t), PackageBillExtractor.decodeTracking(PackageBillExtractor.encodeTracking(listOf(t))))
        // rows saved by older versions still decode (status null = needs re-reading)
        assertNull(PackageBillExtractor.decodeTracking("UPS|1Z999|https://u").single().status)
    }

    @Test fun trackingCarriesStatus() {
        val t = PackageBillExtractor.tracking("Your package is out for delivery", "USPS tracking 9361289719470551049796")
        assertTrue(t.isNotEmpty())
        assertEquals(PackageStatus.OUT_FOR_DELIVERY, t.first().status)
    }
}
