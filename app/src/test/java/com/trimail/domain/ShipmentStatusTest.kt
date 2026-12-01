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

class LiveTrackingTest {
    @org.junit.Test fun ignoresPreviousPackagePage() {
        val page = "Tracking 385573747699\nYour item was delivered in or at the mailbox on November 30."
        org.junit.Assert.assertNull(com.trimail.domain.classify.ShipmentStatus.readLivePage("9436250206079013099283", page))
    }

    @org.junit.Test fun uspsPage() {
        val page = """
            USPS Tracking®
            Tracking Number:
            9436250206079013099283
            Copy
            Latest Update
            Your item was delivered in or at the mailbox at 1:42 pm on October 31, 2026 in CHEYENNE, WY 82001.
            Delivered
            Delivered, In/At Mailbox
            CHEYENNE, WY 82001
            October 31, 2026, 1:42 pm
            Out for Delivery
            CHEYENNE, WY 82001
        """.trimIndent()
        val r = com.trimail.domain.classify.ShipmentStatus.readLivePage("9436250206079013099283", page)!!
        org.junit.Assert.assertEquals(com.trimail.domain.model.PackageStatus.DELIVERED, r.status)
        org.junit.Assert.assertEquals("Cheyenne, WY", r.location)
    }

    @org.junit.Test fun fedexInTransit() {
        val page = "FedEx\nTRACKING ID\n385573747699\nIn transit\nOn the way\nMEMPHIS, TN\nEstimated delivery\nTue 12/1"
        val r = com.trimail.domain.classify.ShipmentStatus.readLivePage("385573747699", page)!!
        org.junit.Assert.assertEquals(com.trimail.domain.model.PackageStatus.IN_TRANSIT, r.status)
        org.junit.Assert.assertEquals("Memphis, TN", r.location)
    }

    @org.junit.Test fun etaDates() {
        val sent = java.time.LocalDate.of(2026, 10, 28).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        org.junit.Assert.assertEquals(java.time.LocalDate.of(2026, 10, 31), com.trimail.domain.classify.ShipmentStatus.etaDate("Saturday, October 31", sent))
        org.junit.Assert.assertEquals(java.time.LocalDate.of(2026, 10, 29), com.trimail.domain.classify.ShipmentStatus.etaDate("Tomorrow", sent))
    }

    @org.junit.Test fun oldEmailOnlyPackageIsLikelyDelivered() {
        val day = 86_400_000L
        val now = java.time.LocalDate.of(2026, 11, 29).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val sent = now - 30 * day
        val m = com.trimail.domain.model.EmailMessage(
            key = "k", accountId = "a", threadKey = "t", folder = com.trimail.domain.model.Folder.INBOX, fromName = "Jomashop", fromEmail = "x@jomashop.com",
            to = emptyList(), cc = emptyList(), subject = "s", snippet = "", bodyText = "", bodyHtml = null,
            dateMillis = sent, isRead = true, isStarred = false, isOutgoing = false, hasAttachments = false,
            category = com.trimail.domain.model.Category.RECEIPTS, needsReply = false, listUnsubscribe = null, listUnsubscribePost = null, messageIdHeader = null,
            references = null, snoozedUntil = null, pinned = false, muted = false, labels = emptyList(),
            tracking = listOf(com.trimail.domain.model.TrackingInfo("USPS", "9436", "u", com.trimail.domain.model.PackageStatus.IN_TRANSIT, null, "Saturday, October 31")),
            billDueDate = null, billAmount = null,
        )
        val p = com.trimail.domain.classify.ShipmentStatus.group(listOf(m), now).single()
        org.junit.Assert.assertEquals(com.trimail.domain.model.PackageStatus.DELIVERED, p.status)
        org.junit.Assert.assertTrue(p.assumed)
    }
}

class LivePageStepperTest {
    /** USPS in-transit page: the greyed-out step list must not count as "Delivered". */
    @org.junit.Test fun uspsStepListIsNotDelivered() {
        val page = """
            USPS Tracking®
            FAQs
            Remove
            Tracking Number:
            9235990416422801242751
            Copy
            Add to Informed Delivery
            Expected Delivery by
            FRIDAY
            4
            December
            2026
            by
            9:00pm
            Your item arrived at our NORTHWEST ROCHESTER NY DISTRIBUTION CENTER origin facility on November 28, 2026 at 8:18 pm. The item is currently in transit to the destination.
            Get More Out of USPS Tracking:
            USPS Tracking Plus®
            Delivered
            Out for Delivery
            Preparing for Delivery
            On the Way
            In Transit to Next Facility
            November 29, 2026
        """.trimIndent()
        val r = com.trimail.domain.classify.ShipmentStatus.readLivePage("9235990416422801242751", page)!!
        org.junit.Assert.assertEquals(com.trimail.domain.model.PackageStatus.IN_TRANSIT, r.status)
        org.junit.Assert.assertEquals("Friday, December 4", r.eta)
    }
}
