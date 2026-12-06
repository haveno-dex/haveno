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

package haveno.core.network.p2p.seed;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import haveno.common.config.Config;
import haveno.core.federation.FederationManager;
import haveno.network.p2p.NodeAddress;
import haveno.network.p2p.seed.SeedNodeRepository;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;

// If a new BaseCurrencyNetwork type gets added we need to add the resource file for it as well!
@Slf4j
@Singleton
public class DefaultSeedNodeRepository implements SeedNodeRepository {
    //TODO add support for localhost addresses
    private static final Pattern pattern = Pattern.compile("^([a-z0-9]+\\.onion:\\d+)");
    private static final String ENDING = ".seednodes";
    private final Collection<NodeAddress> cache = new HashSet<>();
    private final Config config;
    private final FederationManager federationManager;

    @Inject
    public DefaultSeedNodeRepository(Config config, FederationManager federationManager) {
        this.config = config;
        this.federationManager = federationManager;
    }

    private void reload() {
        try {
            cache.clear();

            if (!federationManager.isFederationEnabled()) {
                // Legacy mode keeps the previous override semantics exactly: explicit seeds replace
                // the bundled list and are not subject to bannedSeedNodes.
                if (!config.seedNodes.isEmpty()) {
                    config.seedNodes.forEach(s -> cache.add(new NodeAddress(s)));
                    return;
                }
                cache.addAll(getSeedNodeAddressesFromPropertyFile(config.baseCurrencyNetwork.name().toLowerCase()));
            } else {
                // In federation mode explicit seeds are always included, and enabled manifest
                // seeds are added so one client can bootstrap every configured network.
                config.seedNodes.stream().filter(e -> !e.isEmpty()).forEach(s -> cache.add(new NodeAddress(s)));
                federationManager.getSeedNodes().forEach(s -> cache.add(new NodeAddress(s)));
            }

            // filter
            cache.removeAll(
                    config.bannedSeedNodes.stream()
                            .filter(n -> !n.isEmpty())
                            .map(NodeAddress::new)
                            .collect(Collectors.toSet()));

            log.info("Seed nodes: {}", cache);
        } catch (Throwable t) {
            log.error("exception in DefaultSeedNodeRepository", t);
            t.printStackTrace();
            throw t;
        }
    }

    public static Optional<BufferedReader> readSeedNodePropertyFile(String fileName) {
        InputStream fileInputStream = DefaultSeedNodeRepository.class.getClassLoader().getResourceAsStream(
                fileName + ENDING);
        if (fileInputStream == null) {
            return Optional.empty();
        }
        return Optional.of(new BufferedReader(new InputStreamReader(fileInputStream)));
    }

    public static List<NodeAddress> getSeedNodeAddressesFromPropertyFile(String fileName) {
        List<NodeAddress> list = new ArrayList<>();
        readSeedNodePropertyFile(fileName).ifPresent(seedNodeFile -> {
            seedNodeFile.lines().forEach(line -> {
                Matcher matcher = pattern.matcher(line);
                if (matcher.find())
                    list.add(new NodeAddress(matcher.group(1)));

                // Maybe better include in regex...
                if (line.startsWith("localhost")) {
                    String[] strings = line.split(" \\(@");
                    String node = strings[0];
                    list.add(new NodeAddress(node));
                }
            });
        });
        return list;
    }

    @Override
    public Collection<NodeAddress> getSeedNodeAddresses() {
        if (cache.isEmpty())
            reload();

        return cache;
    }

    @Override
    public boolean isSeedNode(NodeAddress nodeAddress) {
        if (cache.isEmpty())
            reload();
        return cache.contains(nodeAddress);
    }
}
