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

package haveno.network.p2p.peers.getdata;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import com.google.inject.Inject;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.app.Version;
import haveno.common.proto.network.NetworkEnvelope;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.network.CloseConnectionReason;
import haveno.network.p2p.network.Connection;
import haveno.network.p2p.network.ConnectionListener;
import haveno.network.p2p.network.MessageListener;
import haveno.network.p2p.network.NetworkNode;
import haveno.network.p2p.network.OutboundConnection;
import haveno.network.p2p.peers.PeerManager;
import haveno.network.p2p.peers.getdata.messages.GetDataRequest;
import haveno.network.p2p.peers.peerexchange.Peer;
import haveno.network.p2p.seed.SeedNodeRepository;
import haveno.network.p2p.storage.P2PDataStorage;
import haveno.network.utils.EventThrottler;
import haveno.network.utils.EventThrottler.ThrottleResult;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.Nullable;

@Slf4j
public class RequestDataManager implements MessageListener, ConnectionListener, PeerManager.Listener {
    private static final long RETRY_DELAY_SEC = 10;
    // delay before retrying another bounded sync cycle after giving up with data known incomplete
    private static final long RESYNC_DELAY_MIN = 10;
    // How many seeds we request the PreliminaryGetDataRequest from
    private static int NUM_SEEDS_FOR_PRELIMINARY_REQUEST = 3;
    // how many seeds additional to the first responding PreliminaryGetDataRequest seed we request the GetUpdatedDataRequest from
    private static int NUM_ADDITIONAL_SEEDS_FOR_UPDATE_REQUEST = 1;
    private static int MAX_REPEATED_REQUESTS = 30;
    // Absolute ceiling on data requests per sync cycle. Generous so any realistic initial sync completes in one
    // startup, but bounds a misbehaving peer that streams endless data from looping indefinitely.
    private static final int MAX_TOTAL_REQUESTS = 2000;
    private boolean isPreliminaryDataRequest = true;


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Listener
    ///////////////////////////////////////////////////////////////////////////////////////////

    public interface Listener {
        void onPreliminaryDataReceived();

        void onUpdatedDataReceived();

        void onDataReceived();

        default void onNoPeersAvailable() {
        }

        default void onNoSeedNodeAvailable() {
        }
    }

    public interface ResponseListener {
        void onSuccess(int serializedSize);

        void onFault();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Class fields
    ///////////////////////////////////////////////////////////////////////////////////////////

    private final NetworkNode networkNode;
    private final P2PDataStorage dataStorage;
    private final PeerManager peerManager;
    private final List<NodeAddress> seedNodeAddresses;
    private final List<ResponseListener> responseListeners = new CopyOnWriteArrayList<>();
    private final EventThrottler retryLogThrottler = new EventThrottler(1, TimeUnit.MINUTES);

    // As we use Guice injection we cannot set the listener in our constructor but the P2PService calls the setListener
    // in it's constructor so we can guarantee it is not null.
    private Listener listener;

    private final Map<NodeAddress, RequestDataHandler> handlerMap = new HashMap<>();
    private final Map<String, GetDataRequestHandler> getDataRequestHandlers = new HashMap<>();
    private Optional<NodeAddress> nodeAddressOfPreliminaryDataRequest = Optional.empty();
    private Timer retryTimer;
    private Timer resyncTimer;
    private boolean dataUpdateRequested;
    private boolean allDataReceived;
    private boolean stopped;
    // Counts data requests since the last one that made progress; reset when new data arrives.
    private int numRepeatedRequests = 0;
    // Counts all data requests in the current sync cycle; bounds total work regardless of progress.
    private int numTotalRequests = 0;
    // Non-seed peers already tried in the current sync cycle; exhausting all candidates ends the
    // cycle instead of looping over unreachable peers without pause (peers are not purged while offline).
    private final Set<NodeAddress> attemptedNonSeedNodes = new HashSet<>();
    // Requests to peers outside the sync cycle, kept apart so they never count as pending sync work.
    private final Map<NodeAddress, RequestDataHandler> targetedHandlerMap = new ConcurrentHashMap<>();
    // A failed redundant request is not exhaustion if the current sync cycle completed and no truncated chain is unfinished.
    private volatile int syncCycle = 0;
    private volatile int completedSyncCycle = -1;
    private final Set<NodeAddress> truncatedNodes = ConcurrentHashMap.newKeySet();

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Inject
    public RequestDataManager(NetworkNode networkNode,
                              SeedNodeRepository seedNodeRepository,
                              P2PDataStorage dataStorage,
                              PeerManager peerManager) {
        this.networkNode = networkNode;
        this.dataStorage = dataStorage;
        this.peerManager = peerManager;

        this.networkNode.addMessageListener(this);
        this.networkNode.addConnectionListener(this);
        this.peerManager.addListener(this);

        this.seedNodeAddresses = new ArrayList<>(seedNodeRepository.getSeedNodeAddresses());
        // We shuffle only once so that we use the same seed nodes for preliminary and updated data requests.
        Collections.shuffle(seedNodeAddresses);

        this.networkNode.nodeAddressProperty().addListener((observable, oldValue, myAddress) -> {
            if (myAddress != null) {
                seedNodeAddresses.remove(myAddress);
                if (seedNodeRepository.isSeedNode(myAddress)) {
                    NUM_SEEDS_FOR_PRELIMINARY_REQUEST = 4;
                    NUM_ADDITIONAL_SEEDS_FOR_UPDATE_REQUEST = 2;
                    MAX_REPEATED_REQUESTS = 100;
                }
            }
        });
    }

    public void shutDown() {
        stopped = true;
        stopRetryTimer();
        stopResyncTimer();
        networkNode.removeMessageListener(this);
        networkNode.removeConnectionListener(this);
        peerManager.removeListener(this);
        closeAllHandlers();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // API
    ///////////////////////////////////////////////////////////////////////////////////////////

    // We only support one listener as P2PService will manage calls on other clients in the correct order of execution.
    // The listener is set from the P2PService constructor so we can guarantee it is not null.
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void requestPreliminaryData() {
        attemptedNonSeedNodes.clear();
        syncCycle++;
        ArrayList<NodeAddress> nodeAddresses = new ArrayList<>(seedNodeAddresses);
        if (!nodeAddresses.isEmpty()) {
            ArrayList<NodeAddress> finalNodeAddresses = new ArrayList<>(nodeAddresses);
            final int size = Math.min(NUM_SEEDS_FOR_PRELIMINARY_REQUEST, finalNodeAddresses.size());
            for (int i = 0; i < size; i++) {
                NodeAddress nodeAddress = finalNodeAddresses.get(i);
                nodeAddresses.remove(nodeAddress);
                // We clone list to avoid mutable change during iterations
                List<NodeAddress> remainingNodeAddresses = new ArrayList<>(nodeAddresses);
                UserThread.runAfter(() -> requestData(nodeAddress, remainingNodeAddresses), (i * 200 + 1), TimeUnit.MILLISECONDS);
            }

            isPreliminaryDataRequest = true;
        } else {
            checkNotNull(listener).onNoSeedNodeAvailable();
        }
    }

    // Only outbound connections bind the seed address to the peer we dialed.
    public boolean requestDataFromSeed() {
        List<Connection> seeds = networkNode.getConfirmedConnections().stream()
                .filter(connection -> connection instanceof OutboundConnection && !connection.isStopped())
                .filter(peerManager::isSeedNode)
                .collect(Collectors.toList());
        Connection seed = null;
        NodeAddress address;
        if (seeds.isEmpty()) {
            // let an active sync finish before opening a connection for a single request
            if (!handlerMap.isEmpty()) return false;
            List<NodeAddress> candidates = getFilteredList(new ArrayList<>(seedNodeAddresses), Collections.emptyList());
            if (candidates.isEmpty()) return false;
            Collections.shuffle(candidates);
            address = candidates.get(0);
        } else {
            Collections.shuffle(seeds);
            seed = seeds.get(0);
            address = seed.getPeersNodeAddressOptional().get();
            // a sync paging through this seed uses the same connection, and marks the seed before dropping its handler
            if (handlerMap.containsKey(address) || truncatedNodes.contains(address)) return false;
        }

        RequestDataHandler handler = createTargetedHandler(address);
        if (handler == null) return false;
        handler.requestDataFromSeed(address, seed);
        return true;
    }

    // Requests data missing from our store from one peer outside the seed node sync cycle, e.g. a seed pulling payloads
    // held only by an arbitrator. A truncated response is not repeated since later requests exclude what was received.
    public void requestUpdateDataFrom(NodeAddress nodeAddress) {
        RequestDataHandler handler = createTargetedHandler(nodeAddress);
        if (handler != null) handler.requestData(nodeAddress, true);
    }

    @Nullable
    private RequestDataHandler createTargetedHandler(NodeAddress nodeAddress) {
        if (stopped || handlerMap.containsKey(nodeAddress) || nodeAddress.equals(networkNode.getNodeAddress())) return null;
        RequestDataHandler existingHandler = targetedHandlerMap.get(nodeAddress);
        if (existingHandler != null) {
            if (!existingHandler.isStale()) return null;
            log.warn("We found a stale targeted data request to peer {}. We stop it and request again.", nodeAddress.getFullAddress());
            existingHandler.cancel();
            targetedHandlerMap.remove(nodeAddress, existingHandler);
        }
        RequestDataHandler requestDataHandler = new RequestDataHandler(networkNode, dataStorage, peerManager,
                new RequestDataHandler.Listener() {
                    @Override
                    public void onComplete(boolean wasTruncated, int numNewItems) {
                        targetedHandlerMap.remove(nodeAddress);
                        if (numNewItems > 0) log.info("Received {} data items missing from our store from {}", numNewItems, nodeAddress.getFullAddress());
                    }

                    @Override
                    public void onFault(String errorMessage, @Nullable Connection connection) {
                        targetedHandlerMap.remove(nodeAddress);
                        log.debug("Requesting data from {} failed: {}", nodeAddress.getFullAddress(), errorMessage);
                    }
                });
        targetedHandlerMap.put(nodeAddress, requestDataHandler);
        return requestDataHandler;
    }

    public void requestUpdateData() {
        checkArgument(nodeAddressOfPreliminaryDataRequest.isPresent(), "nodeAddressOfPreliminaryDataRequest must be present");
        dataUpdateRequested = true;
        isPreliminaryDataRequest = false;
        attemptedNonSeedNodes.clear();
        syncCycle++;
        List<NodeAddress> nodeAddresses = new ArrayList<>(seedNodeAddresses);
        if (!nodeAddresses.isEmpty()) {
            // We use the node we have already connected to to request again
            nodeAddressOfPreliminaryDataRequest.ifPresent(candidate -> {
                nodeAddresses.remove(candidate);
                requestData(candidate, nodeAddresses);

                ArrayList<NodeAddress> finalNodeAddresses = new ArrayList<>(nodeAddresses);
                int numRequests = 0;
                for (int i = 0; i < finalNodeAddresses.size() && numRequests < NUM_ADDITIONAL_SEEDS_FOR_UPDATE_REQUEST; i++) {
                    NodeAddress nodeAddress = finalNodeAddresses.get(i);

                    // It might be that we have a prelim. request open for the same seed, if so we skip to the next
                    // but keep the busy node in the remaining list so failover can still reach it.
                    if (!handlerMap.containsKey(nodeAddress)) {
                        nodeAddresses.remove(nodeAddress);
                        UserThread.runAfter(() -> requestData(nodeAddress, nodeAddresses), (i * 200 + 1), TimeUnit.MILLISECONDS);
                        numRequests++;
                    }
                }
            });
        }
    }

    public Optional<NodeAddress> getNodeAddressOfPreliminaryDataRequest() {
        return nodeAddressOfPreliminaryDataRequest;
    }

    public void addResponseListener(ResponseListener responseListener) {
        responseListeners.add(responseListener);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // ConnectionListener implementation
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void onConnection(Connection connection) {
    }

    @Override
    public void onDisconnect(CloseConnectionReason closeConnectionReason, Connection connection) {
        closeHandler(connection);

        // release any inbound request handler tied to the closed connection
        GetDataRequestHandler getDataRequestHandler = getDataRequestHandlers.remove(connection.getUid());
        if (getDataRequestHandler != null) getDataRequestHandler.stop();

        if (peerManager.isPeerBanned(closeConnectionReason, connection) && connection.getPeersNodeAddressOptional().isPresent()) {
            NodeAddress nodeAddress = connection.getPeersNodeAddressOptional().get();
            seedNodeAddresses.remove(nodeAddress);
            handlerMap.remove(nodeAddress);
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // PeerManager.Listener implementation
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void onAllConnectionsLost() {
        closeAllHandlers();
        stopRetryTimer();
        restart();
    }

    @Override
    public void onNewConnectionAfterAllConnectionsLost() {
        restart();
    }

    @Override
    public void onAwakeFromStandby() {
        closeAllHandlers();
        // restart even if all connections were lost in standby; requesting data opens new connections
        restart();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // MessageListener implementation
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void onMessage(NetworkEnvelope networkEnvelope, Connection connection) {
        if (networkEnvelope instanceof GetDataRequest) {
            if (!stopped) {
                GetDataRequest getDataRequest = (GetDataRequest) networkEnvelope;
                if (getDataRequest.getVersion() == null || !Version.isNewVersion(getDataRequest.getVersion(), "0.0.0")) {
                    connection.shutDown(CloseConnectionReason.MANDATORY_CAPABILITIES_NOT_SUPPORTED);
                    return;
                }
                final String uid = connection.getUid();
                GetDataRequestHandler existingHandler = getDataRequestHandlers.get(uid);
                if (existingHandler != null && existingHandler.isStale()) {
                    // Abandon the stale handler so the new request is served instead of dropped.
                    log.warn("We found a stale GetDataRequestHandler for connection {}. We stop it and handle the new request.", uid);
                    existingHandler.stop();
                    getDataRequestHandlers.remove(uid);
                }
                if (!getDataRequestHandlers.containsKey(uid)) {
                    GetDataRequestHandler getDataRequestHandler = new GetDataRequestHandler(networkNode, dataStorage,
                            new GetDataRequestHandler.Listener() {
                                @Override
                                public void onComplete(int serializedSize) {
                                    getDataRequestHandlers.remove(uid);
                                    log.trace("requestDataHandshake completed.\n\tConnection={}", connection);

                                    responseListeners.forEach(listener -> listener.onSuccess(serializedSize));
                                }

                                @Override
                                public void onFault(String errorMessage, @Nullable Connection connection) {
                                    getDataRequestHandlers.remove(uid);
                                    if (!stopped) {
                                        log.trace("GetDataRequestHandler failed.\n\tConnection={}\n\t" +
                                                "ErrorMessage={}", connection, errorMessage);
                                        peerManager.handleConnectionFault(connection);

                                        responseListeners.forEach(ResponseListener::onFault);
                                    } else {
                                        log.warn("We have stopped already. We ignore that getDataRequestHandler.handle.onFault call.");
                                    }
                                }
                            });
                    getDataRequestHandlers.put(uid, getDataRequestHandler);
                    getDataRequestHandler.handle(getDataRequest, connection);
                } else {
                    // Expected when the peer re-requests while our response is still in flight; the handler resolves or goes stale on its own.
                    log.debug("We have already a GetDataRequestHandler for that connection started. We ignore the new request.");
                }
            } else {
                log.warn("We have stopped already. We ignore that onMessage call.");
            }
        }
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // RequestData
    ///////////////////////////////////////////////////////////////////////////////////////////

    private void requestData(NodeAddress nodeAddress, List<NodeAddress> remainingNodeAddresses) {
        if (!stopped) {
            // the sync cycle takes precedence over a targeted request to the same peer, which the periodic pull repeats later
            RequestDataHandler targetedHandler = targetedHandlerMap.remove(nodeAddress);
            if (targetedHandler != null) targetedHandler.cancel();
            if (!handlerMap.containsKey(nodeAddress)) {
                boolean preliminaryRequest = isPreliminaryDataRequest;
                int requestSyncCycle = syncCycle;
                RequestDataHandler requestDataHandler = new RequestDataHandler(networkNode, dataStorage, peerManager,
                        new RequestDataHandler.Listener() {
                            @Override
                            public void onComplete(boolean wasTruncated, int numNewItems) {
                                log.trace("RequestDataHandshake of outbound connection complete. nodeAddress={}",
                                        nodeAddress);
                                stopRetryTimer();

                                // A truncated response that delivered new data is progress, so reset the repeat
                                // counter. The limit then only bounds requests that fail to make progress, letting
                                // a large initial sync page through all data within a single startup.
                                if (numNewItems > 0) numRepeatedRequests = 0;

                                if (wasTruncated) {
                                    truncatedNodes.add(nodeAddress);
                                } else {
                                    truncatedNodes.remove(nodeAddress);
                                    if (requestSyncCycle == syncCycle) completedSyncCycle = requestSyncCycle;
                                }

                                // need to remove before listeners are notified as they cause the update call
                                handlerMap.remove(nodeAddress);

                                // 1. We get a response from requestPreliminaryData
                                if (!nodeAddressOfPreliminaryDataRequest.isPresent()) {
                                    nodeAddressOfPreliminaryDataRequest = Optional.of(nodeAddress);
                                    // We delay because it can be that we get the HS published before we receive the
                                    // preliminary data and the onPreliminaryDataReceived call triggers the
                                    // dataUpdateRequested set to true, so we would also call the onUpdatedDataReceived.
                                    UserThread.runAfter(checkNotNull(listener)::onPreliminaryDataReceived, 100, TimeUnit.MILLISECONDS);
                                }

                                // 2. Later we get a response from requestUpdatesData
                                if (dataUpdateRequested && !preliminaryRequest) {
                                    dataUpdateRequested = false;
                                    checkNotNull(listener).onUpdatedDataReceived();
                                }

                                if (wasTruncated) {
                                    if (numRepeatedRequests < MAX_REPEATED_REQUESTS && numTotalRequests < MAX_TOTAL_REQUESTS) {
                                        // If we had allDataReceived already set to true but get a response with truncated flag,
                                        // we still repeat the request to that node for higher redundancy. Otherwise, one seed node
                                        // providing incomplete data would stop others to fill the gaps.
                                        log.info("DataResponse did not contain all data, so we repeat request until we got all data");
                                        UserThread.runAfter(() -> requestData(nodeAddress, remainingNodeAddresses), 2);
                                    } else {
                                        // data is known incomplete, so retry another bounded sync cycle later instead of waiting for a restart
                                        scheduleResync();
                                        if (!allDataReceived) {
                                            allDataReceived = true;
                                            log.warn("\n#################################################################\n" +
                                                    "Loading initial data from {} did not complete after {} requests without progress or {} total requests. Retrying in {} minutes.\n" +
                                                    "#################################################################\n", nodeAddress, MAX_REPEATED_REQUESTS, MAX_TOTAL_REQUESTS, RESYNC_DELAY_MIN);
                                            checkNotNull(listener).onDataReceived();
                                        }
                                    }
                                } else if (!allDataReceived) {
                                    allDataReceived = true;
                                    log.info("\n\n#################################################################\n" +
                                            "Loading initial data from {} completed\n" +
                                            "#################################################################\n", nodeAddress);
                                    checkNotNull(listener).onDataReceived();
                                }

                                // A failed update can have exhausted failover while this preliminary request was busy.
                                // Use the now-responsive peer to finish the address-bearing handshake.
                                if (preliminaryRequest && dataUpdateRequested && handlerMap.isEmpty() && !wasTruncated) {
                                    requestData(nodeAddress, remainingNodeAddresses);
                                }
                            }

                            @Override
                            public void onFault(String errorMessage, @Nullable Connection connection) {
                                log.trace("requestDataHandshake with outbound connection failed.\n\tnodeAddress={}\n\t" +
                                        "ErrorMessage={}", nodeAddress, errorMessage);

                                peerManager.handleConnectionFault(nodeAddress);
                                handlerMap.remove(nodeAddress);

                                remainingNodeAddresses.removeIf(peerManager::isPeerUnavailable);
                                if (!remainingNodeAddresses.isEmpty()) {
                                    log.debug("There are remaining nodes available for requesting data. " +
                                            "We will try requestDataFromPeers again.");
                                    NodeAddress nextCandidate = remainingNodeAddresses.get(0);
                                    remainingNodeAddresses.remove(nextCandidate);
                                    requestData(nextCandidate, remainingNodeAddresses);
                                } else if (!handlerMap.isEmpty()) {
                                    log.debug("We could not connect to seed node {} but we have other connection attempts open.", nodeAddress.getFullAddress());
                                } else if (completedSyncCycle == syncCycle && truncatedNodes.isEmpty()) {
                                    // keep redundancy through non-seed peers, but do not restart since data was already received
                                    if (!requestFromNonSeedNodePeers()) log.debug("Request to {} failed but data was already received in this sync cycle.", nodeAddress.getFullAddress());
                                } else {
                                    // If not other connection attempts are in the handlerMap we assume that no seed
                                    // nodes are available.
                                    log.debug("There is no remaining node available for requesting data. " +
                                            "That is expected if no other node is online.\n\t" +
                                            "We will try to use reported peers (if no available we use persisted peers) " +
                                            "and try again to request data from our seed nodes after a random pause.");

                                    // Notify listeners
                                    if (!nodeAddressOfPreliminaryDataRequest.isPresent()) {
                                        if (peerManager.isSeedNode(nodeAddress)) {
                                            checkNotNull(listener).onNoSeedNodeAvailable();
                                        } else {
                                            checkNotNull(listener).onNoPeersAvailable();
                                        }
                                    }

                                    boolean requested = requestFromNonSeedNodePeers();

                                    // retry until a node is reachable, else data missed while offline or at bootstrap is only fetched on app restart
                                    if (!requested) {
                                        ThrottleResult throttleResult = retryLogThrottler.onEvent();
                                        if (!throttleResult.throttled) {
                                            log.warn("Data request attempts exhausted. Retrying in {} seconds ({} similar messages suppressed).",
                                                    RETRY_DELAY_SEC, throttleResult.throttledCount);
                                        }
                                        restart();
                                    }
                                }
                            }
                        });
                handlerMap.put(nodeAddress, requestDataHandler);
                numRepeatedRequests++;
                numTotalRequests++;
                requestDataHandler.requestData(nodeAddress, preliminaryRequest);
            } else {
                RequestDataHandler existingHandler = handlerMap.get(nodeAddress);
                if (existingHandler.isStale()) {
                    // Abandon the stale handler and request again instead of skipping the node indefinitely.
                    log.warn("We found a stale requestDataHandshake to peer {}. We stop it and request again.", nodeAddress.getFullAddress());
                    existingHandler.stop();
                    handlerMap.remove(nodeAddress);
                    requestData(nodeAddress, remainingNodeAddresses);
                    return;
                }

                // Expected when parallel request chains overlap; the in-flight handler resolves or goes stale on its own.
                log.debug("We have started already a requestDataHandshake to peer. nodeAddress={}", nodeAddress);

                // This node is already being requested by another parallel chain, so continue
                // failover with the next remaining seed instead of dead-ending here.
                if (!remainingNodeAddresses.isEmpty()) {
                    NodeAddress nextCandidate = remainingNodeAddresses.get(0);
                    remainingNodeAddresses.remove(nextCandidate);
                    requestData(nextCandidate, remainingNodeAddresses);
                }
            }
        } else {
            log.warn("We have stopped already. We ignore that requestData call.");
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Utils
    ///////////////////////////////////////////////////////////////////////////////////////////

    private boolean requestFromNonSeedNodePeers() {
        List<NodeAddress> excluded = new ArrayList<>(attemptedNonSeedNodes);
        List<NodeAddress> list = getFilteredNonSeedNodeList(getSortedNodeAddresses(peerManager.getReportedPeers()), excluded);
        excluded.addAll(list);
        List<NodeAddress> filteredPersistedPeers = getFilteredNonSeedNodeList(getSortedNodeAddresses(peerManager.getPersistedPeers()), excluded);
        list.addAll(filteredPersistedPeers);

        if (!list.isEmpty()) {
            attemptedNonSeedNodes.addAll(list); // the failover chain consumes the whole list before any repeat pass
            NodeAddress nextCandidate = list.get(0);
            list.remove(nextCandidate);
            requestData(nextCandidate, list);
            return true;
        }
        return false;
    }

    private void restart() {
        if (!stopped && retryTimer == null) {
            retryTimer = UserThread.runAfter(() -> {
                        if (stopped) return;
                        numRepeatedRequests = 0; // reset the repeat limit per sync cycle
                        numTotalRequests = 0;
                        attemptedNonSeedNodes.clear();
                        syncCycle++;

                        stopRetryTimer();

                        // We create a new list of candidates
                        // 1. shuffled seedNodes
                        // 2. reported peers sorted by last activity date
                        // 3. Add as last persisted peers sorted by last activity date
                        List<NodeAddress> list = getFilteredList(new ArrayList<>(seedNodeAddresses), new ArrayList<>());
                        Collections.shuffle(list);

                        List<NodeAddress> filteredReportedPeers = getFilteredNonSeedNodeList(getSortedNodeAddresses(peerManager.getReportedPeers()), list);
                        list.addAll(filteredReportedPeers);

                        List<NodeAddress> filteredPersistedPeers = getFilteredNonSeedNodeList(getSortedNodeAddresses(peerManager.getPersistedPeers()), list);
                        list.addAll(filteredPersistedPeers);

                        // mark queued non-seed peers so the exhaustion fallback does not dial them again this cycle
                        attemptedNonSeedNodes.addAll(filteredReportedPeers);
                        attemptedNonSeedNodes.addAll(filteredPersistedPeers);

                        // prefer connected nodes so short wake windows complete before unreachable candidates time out
                        Set<NodeAddress> connectedNodes = networkNode.getAllConnections().stream()
                                .flatMap(connection -> connection.getPeersNodeAddressOptional().stream())
                                .collect(Collectors.toSet());
                        list.sort(Comparator.comparing(e -> !connectedNodes.contains(e)));

                        if (!list.isEmpty()) {
                            NodeAddress nextCandidate = list.get(0);
                            list.remove(nextCandidate);
                            requestData(nextCandidate, list);

                            // after bootstrap, also refresh from additional seeds so data missing on any single node is filled
                            if (allDataReceived) {
                                int numRequests = 0;
                                List<NodeAddress> seedCandidates = list.stream().filter(peerManager::isSeedNode).collect(Collectors.toList());
                                for (int i = 0; i < seedCandidates.size() && numRequests < NUM_ADDITIONAL_SEEDS_FOR_UPDATE_REQUEST; i++) {
                                    NodeAddress nodeAddress = seedCandidates.get(i);
                                    if (!handlerMap.containsKey(nodeAddress)) {
                                        list.remove(nodeAddress);
                                        requestData(nodeAddress, list);
                                        numRequests++;
                                    }
                                }
                            }
                        }
                    },
                    RETRY_DELAY_SEC);
        }
    }

    private List<NodeAddress> getSortedNodeAddresses(Collection<Peer> collection) {
        return new ArrayList<>(collection)
                .stream()
                .sorted((o1, o2) -> o2.getDate().compareTo(o1.getDate()))
                .map(Peer::getNodeAddress)
                .collect(Collectors.toList());
    }

    private List<NodeAddress> getFilteredList(Collection<NodeAddress> collection, List<NodeAddress> list) {
        return collection.stream()
                .filter(e -> !list.contains(e) &&
                        !peerManager.isSelf(e) &&
                        !peerManager.isPeerUnavailable(e))
                .collect(Collectors.toList());
    }

    private List<NodeAddress> getFilteredNonSeedNodeList(Collection<NodeAddress> collection, List<NodeAddress> list) {
        return getFilteredList(collection, list).stream()
                .filter(e -> !peerManager.isSeedNode(e))
                .collect(Collectors.toList());
    }

    // Retries a full sync cycle after a give-up with incomplete data. Repeats via the give-up path until a
    // cycle completes, so missing data is eventually fetched without an application restart.
    private void scheduleResync() {
        if (resyncTimer == null) {
            resyncTimer = UserThread.runAfter(() -> {
                resyncTimer = null;
                restart();
            }, RESYNC_DELAY_MIN, TimeUnit.MINUTES);
        }
    }

    private void stopRetryTimer() {
        if (retryTimer != null) {
            retryTimer.stop();
            retryTimer = null;
        }
    }

    private void stopResyncTimer() {
        if (resyncTimer != null) {
            resyncTimer.stop();
            resyncTimer = null;
        }
    }

    private void closeHandler(Connection connection) {
        Optional<NodeAddress> peersNodeAddressOptional = connection.getPeersNodeAddressOptional();
        if (peersNodeAddressOptional.isPresent()) {
            NodeAddress nodeAddress = peersNodeAddressOptional.get();
            RequestDataHandler targetedHandler = targetedHandlerMap.remove(nodeAddress);
            if (targetedHandler != null) targetedHandler.cancel();
            if (handlerMap.containsKey(nodeAddress)) {
                handlerMap.get(nodeAddress).cancel();
                handlerMap.remove(nodeAddress);
                // a canceled handler reports no fault, so retry unless other requests are still open
                if (!stopped && handlerMap.isEmpty()) restart();
            }
        } else {
            log.trace("closeRequestDataHandler: nodeAddress not set in connection {}", connection);
        }
    }

    private void closeAllHandlers() {
        handlerMap.values().forEach(RequestDataHandler::cancel);
        handlerMap.clear();
        targetedHandlerMap.values().forEach(RequestDataHandler::cancel);
        targetedHandlerMap.clear();
        getDataRequestHandlers.values().forEach(GetDataRequestHandler::stop);
        getDataRequestHandlers.clear();
    }

}
