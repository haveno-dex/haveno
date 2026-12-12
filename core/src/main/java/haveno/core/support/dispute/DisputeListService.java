/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.core.support.dispute;

import haveno.common.UserThread;
import haveno.common.persistence.PersistenceManager;
import haveno.common.proto.persistable.PersistedDataHost;
import haveno.core.trade.Contract;
import haveno.network.p2p.NodeAddress;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.value.ChangeListener;
import javafx.collections.ObservableList;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Slf4j
public abstract class DisputeListService<T extends DisputeList<Dispute>> implements PersistedDataHost {
    @Getter
    protected final PersistenceManager<T> persistenceManager;
    @Getter
    private final T disputeList;
    @Getter
    private final IntegerProperty numOpenDisputes = new SimpleIntegerProperty();
    private final ChangeListener<Number> badgeCountListener = (observable, oldValue, newValue) -> updateNumOpenDisputes();
    @Getter
    private final Set<String> disputedTradeIds = ConcurrentHashMap.newKeySet(); // accessed from the init, user, and ui threads


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor
    ///////////////////////////////////////////////////////////////////////////////////////////

    public DisputeListService(PersistenceManager<T> persistenceManager) {
        this.persistenceManager = persistenceManager;
        disputeList = getConcreteDisputeList();

        this.persistenceManager.initialize(disputeList, getFileName(), PersistenceManager.Source.PRIVATE);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Abstract methods
    ///////////////////////////////////////////////////////////////////////////////////////////

    protected abstract T getConcreteDisputeList();


    ///////////////////////////////////////////////////////////////////////////////////////////
    // PersistedDataHost
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void readPersisted(Runnable completeHandler) {
        persistenceManager.readPersisted(getFileName(), persisted -> {
            synchronized (persisted.getList()) {
                disputeList.setAll(persisted.getList());
            }
            completeHandler.run();
        },
        completeHandler);
    }

    protected String getFileName() {
        return disputeList.getDefaultStorageFileName();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Public
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void cleanupDisputes(@Nullable Consumer<String> closedDisputeHandler) {
        synchronized (disputeList.getObservableList()) {
            disputeList.stream().forEach(dispute -> {
                String tradeId = dispute.getTradeId();
                if (dispute.isClosed() && closedDisputeHandler != null) {
                    closedDisputeHandler.accept(tradeId);
                }
            });
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Package scope
    ///////////////////////////////////////////////////////////////////////////////////////////

    void onAllServicesInitialized() {
        disputeList.addListener(change -> {
            change.next();
            onDisputesChangeListener(change.getAddedSubList(), change.getRemoved());
        });
        onDisputesChangeListener(disputeList.getList(), null);
    }

    String getNrOfDisputes(boolean isBuyer, Contract contract) {
        return String.valueOf(getObservableList().stream()
                .filter(e -> {
                    Contract contract1 = e.getContract();
                    if (contract1 == null)
                        return false;

                    if (isBuyer) {
                        NodeAddress buyerNodeAddress = contract1.getBuyerNodeAddress();
                        return buyerNodeAddress != null && buyerNodeAddress.equals(contract.getBuyerNodeAddress());
                    } else {
                        NodeAddress sellerNodeAddress = contract1.getSellerNodeAddress();
                        return sellerNodeAddress != null && sellerNodeAddress.equals(contract.getSellerNodeAddress());
                    }
                })
                .collect(Collectors.toSet()).size());
    }

    ObservableList<Dispute> getObservableList() {
        synchronized (disputeList.getObservableList()) {
            return disputeList.getObservableList();
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Private
    ///////////////////////////////////////////////////////////////////////////////////////////

    private void onDisputesChangeListener(List<? extends Dispute> addedList,
                                          @Nullable List<? extends Dispute> removedList) {
        if (removedList != null) {
            synchronized (removedList) {
                removedList.forEach(dispute -> {
                    dispute.getBadgeCountProperty().removeListener(badgeCountListener);
                    // keep the trade id if another dispute for the trade remains, e.g. the peer's dispute
                    if (disputeList.getList().stream().noneMatch(e -> e.getTradeId().equals(dispute.getTradeId()))) disputedTradeIds.remove(dispute.getTradeId());
                });
            }
        }
        synchronized (addedList) {
            addedList.forEach(dispute -> {
                dispute.getBadgeCountProperty().addListener(badgeCountListener);
                disputedTradeIds.add(dispute.getTradeId());
            });
        }
        updateNumOpenDisputes();
    }

    private void updateNumOpenDisputes() {
        synchronized (disputeList.getObservableList()) {
            int numAlerts = disputeList.getList().stream()
                    .mapToInt(dispute -> dispute.getBadgeCountProperty().get())
                    .sum();
            UserThread.execute(() -> numOpenDisputes.set(numAlerts));
        }
    }

    public void requestPersistence() {
        persistenceManager.requestPersistence();
    }

    public void persistNow(@Nullable Runnable completeHandler) {
        persistenceManager.persistNow(completeHandler);
    }
}
