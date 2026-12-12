/*
 * This file is part of Haveno.
 *
 * Haveno is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Haveno is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Haveno. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.core.support.dispute;

import haveno.common.persistence.PersistenceManager;
import haveno.core.support.SupportType;
import haveno.core.support.dispute.arbitration.ArbitrationDisputeListService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.mock;

public class DisputeEqualityTest {

    private static Dispute dispute(String tradeId, int traderId) {
        return new Dispute(0L, tradeId, traderId, true, true, true, null, 0L, 0L,
                null, null, null, null, "", null, null, null, null, null, false, SupportType.ARBITRATION);
    }

    @Test
    public void equalByIdentityAcrossInstances() {
        // Regression: disputeResultProperty (identity equality) was in @EqualsAndHashCode, so two
        // instances of the same dispute never matched, defeating the disputeList.contains() dedup.
        Dispute a = dispute("trade-1", 0);
        Dispute b = dispute("trade-1", 0);
        assertEquals(a, b, "same tradeId+traderId must be equal across distinct instances");
        assertEquals(a.hashCode(), b.hashCode(), "equal disputes must share a hashCode");
    }

    @Test
    public void differByTradeIdOrTrader() {
        Dispute a = dispute("trade-1", 0);
        assertNotEquals(a, dispute("trade-1", 1), "different traderId must not be equal");
        assertNotEquals(a, dispute("trade-2", 0), "different tradeId must not be equal");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void removingOneTradersDisputeClearsOnlyItsAlert() {
        DisputeListService<?> service = new ArbitrationDisputeListService(mock(PersistenceManager.class));
        Dispute peer = dispute("trade-1", 1);
        service.getDisputeList().add(dispute("trade-1", 0));
        service.onAllServicesInitialized();
        service.getDisputeList().add(peer);
        assertEquals(2, service.getNumOpenDisputes().get());

        service.getDisputeList().remove(dispute("trade-1", 0));
        assertEquals(1, service.getNumOpenDisputes().get());
        peer.setDisputeSeen(true);
        assertEquals(0, service.getNumOpenDisputes().get());
    }
}
