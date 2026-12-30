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

package haveno.core.user;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import haveno.common.config.BaseCurrencyNetwork;
import haveno.common.config.Config;
import haveno.common.persistence.PersistenceManager;
import haveno.common.proto.persistable.PersistedDataHost;
import monero.common.NetworkUtils;
import haveno.common.util.Utilities;
import haveno.core.locale.Country;
import haveno.core.locale.CountryUtil;
import haveno.core.locale.CryptoCurrency;
import haveno.core.locale.CurrencyUtil;
import haveno.core.locale.GlobalSettings;
import haveno.core.locale.TradeCurrency;
import haveno.core.locale.TraditionalCurrency;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.PaymentAccountUtil;
import haveno.core.xmr.XmrNodeSettings;
import haveno.core.xmr.nodes.XmrNodes;
import haveno.core.xmr.nodes.XmrNodes.MoneroNodesOption;
import haveno.core.xmr.nodes.XmrNodesSetupPreferences;
import haveno.core.xmr.wallet.Restrictions;
import haveno.network.p2p.network.BridgeAddressProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.collections.ObservableMap;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Delegate;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;

@Slf4j
@Singleton
public final class Preferences implements PersistedDataHost, BridgeAddressProvider {

    public enum UseTorForXmr {
        AFTER_SYNC,
        OFF,
        ON;

        public boolean isUseTorForXmr() {
            return this != UseTorForXmr.OFF;
        }
    }

    public record NetworkSettings(MoneroNodesOption nodes, UseTorForXmr tor, String customNodes) {}

    private static final ArrayList<BlockChainExplorer> XMR_MAIN_NET_EXPLORERS = new ArrayList<>(Arrays.asList(
            new BlockChainExplorer("xmrchain.net", "https://xmrchain.net/tx/")
    ));
    private static final ArrayList<BlockChainExplorer> XMR_STAGE_NET_EXPLORERS = new ArrayList<>(Arrays.asList(
            new BlockChainExplorer("stagenet.xmrchain.net", "https://stagenet.xmrchain.net/tx/")
    ));

    private static final ArrayList<String> XMR_TX_PROOF_SERVICES_CLEAR_NET = new ArrayList<>(Arrays.asList(
            "xmrblocks.monero.emzy.de", // @emzy
            //"explorer.monero.wiz.biz", // @wiz
            "xmrblocks.bisq.services" // @devinbileck
    ));
    private static final ArrayList<String> XMR_TX_PROOF_SERVICES = new ArrayList<>(Arrays.asList(
            "monero3bec7m26vx6si6qo7q7imlaoz45ot5m2b5z2ppgoooo6jx2rqd.onion", // @emzy
            "devinxmrwu4jrfq2zmq5kqjpxb44hx7i7didebkwrtvmvygj4uuop2ad.onion" // @devinbileck
    ));


    private static final ArrayList<String> TX_BROADCAST_SERVICES_CLEAR_NET = new ArrayList<>(Arrays.asList(
            "https://mempool.space/api/tx",         // @wiz
            "https://mempool.emzy.de/api/tx",       // @emzy
            "https://mempool.haveno.services/api/tx"  // @devinbileck
    ));

    private static final ArrayList<String> TX_BROADCAST_SERVICES = new ArrayList<>(Arrays.asList(
            "http://mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion/api/tx",     // @wiz
            "http://mempool4t6mypeemozyterviq3i5de4kpoua65r3qkn5i3kknu5l2cad.onion/api/tx",     // @emzy
            "http://mempoolusb2f67qi7mz2it7n5e77a6komdzx6wftobcduxszkdfun2yd.onion/api/tx"      // @devinbileck
    ));

    public static final boolean USE_SYMMETRIC_SECURITY_DEPOSIT = true;
    public static final int CLEAR_DATA_AFTER_DAYS_DEFAULT = 60; // used with new instance or when existing user has agreed to settings notification
    public static final int CLEAR_DATA_AFTER_DAYS_DISABLED = 99999; // feature effectively disabled until existing user agrees to settings notification


    // node edits, fallback, and filters update this snapshot; Tor changes wait for the next start
    private volatile NetworkSettings effectiveNetworkSettings;
    private boolean publicMoneroNodesBlocked;

    // payload is initialized so the default values are available for Property initialization.
    @Setter
    @Delegate(excludes = ExcludesDelegateMethods.class)
    private PreferencesPayload prefPayload = new PreferencesPayload();
    private boolean initialReadDone = false;

    @Getter
    private final BooleanProperty useAnimationsProperty = new SimpleBooleanProperty(prefPayload.isUseAnimations());
    @Getter
    private final IntegerProperty cssThemeProperty = new SimpleIntegerProperty(prefPayload.getCssTheme());

    private final ObservableList<TraditionalCurrency> traditionalCurrenciesAsObservable = FXCollections.observableArrayList();
    private final ObservableList<CryptoCurrency> cryptoCurrenciesAsObservable = FXCollections.observableArrayList();
    private final ObservableList<TradeCurrency> tradeCurrenciesAsObservable = FXCollections.observableArrayList();
    private final ObservableMap<String, Boolean> dontShowAgainMapAsObservable = FXCollections.observableHashMap();

    private final PersistenceManager<PreferencesPayload> persistenceManager;
    private final Config config;
    private final String xmrNodesFromOptions;
    private final XmrNodes xmrNodes;
    @Getter
    private final BooleanProperty useStandbyModeProperty = new SimpleBooleanProperty(prefPayload.isUseStandbyMode());
    @Getter
    private final BooleanProperty useSoundForNotificationsProperty = new SimpleBooleanProperty(prefPayload.isUseSoundForNotifications());
    @Getter
    private final IntegerProperty repeatNotificationSoundSecondsProperty = new SimpleIntegerProperty(prefPayload.getRepeatNotificationSoundSeconds());
    @Getter
    private final BooleanProperty autoCompleteTradesProperty = new SimpleBooleanProperty(prefPayload.isAutoCompleteTrades());

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Inject
    public Preferences(PersistenceManager<PreferencesPayload> persistenceManager,
                       Config config,
                       @Named(Config.XMR_NODES) String xmrNodesFromOptions,
                       XmrNodes xmrNodes) {

        this.persistenceManager = persistenceManager;
        this.config = config;
        this.xmrNodesFromOptions = xmrNodesFromOptions;
        this.xmrNodes = xmrNodes;

        // css theme is stored globally and unencrypted so it can be applied before login without a theme flash
        Integer cssThemeFromSettings = readCssThemeFromSettings();
        if (cssThemeFromSettings != null) applyCssTheme(cssThemeFromSettings);

        // restore the language before login, while the encrypted preferences are still unavailable
        String userLanguageFromSettings = readUserLanguageFromSettings();
        if (userLanguageFromSettings != null && !userLanguageFromSettings.isEmpty())
            GlobalSettings.setLocale(new Locale(userLanguageFromSettings, GlobalSettings.getLocale().getCountry()));

        useAnimationsProperty.addListener((ov) -> {
            prefPayload.setUseAnimations(useAnimationsProperty.get());
            GlobalSettings.setUseAnimations(prefPayload.isUseAnimations());
            requestPersistence();
        });

        cssThemeProperty.addListener((ov) -> {
            prefPayload.setCssTheme(cssThemeProperty.get());
            writeCssThemeToSettings(cssThemeProperty.get());
        });

        useStandbyModeProperty.addListener((ov) -> {
            prefPayload.setUseStandbyMode(useStandbyModeProperty.get());
            requestPersistence();
        });

        useSoundForNotificationsProperty.addListener((ov) -> {
            prefPayload.setUseSoundForNotifications(useSoundForNotificationsProperty.get());
            requestPersistence();
        });

        repeatNotificationSoundSecondsProperty.addListener((ov) -> {
            prefPayload.setRepeatNotificationSoundSeconds(repeatNotificationSoundSecondsProperty.get());
            requestPersistence();
        });

        autoCompleteTradesProperty.addListener((ov) -> {
            prefPayload.setAutoCompleteTrades(autoCompleteTradesProperty.get());
            requestPersistence();
        });

        traditionalCurrenciesAsObservable.addListener((javafx.beans.Observable ov) -> {
            prefPayload.getTraditionalCurrencies().clear();
            prefPayload.getTraditionalCurrencies().addAll(traditionalCurrenciesAsObservable);
            prefPayload.getTraditionalCurrencies().sort(TradeCurrency::compareTo);
            requestPersistence();
        });
        cryptoCurrenciesAsObservable.addListener((javafx.beans.Observable ov) -> {
            prefPayload.getCryptoCurrencies().clear();
            prefPayload.getCryptoCurrencies().addAll(cryptoCurrenciesAsObservable);
            prefPayload.getCryptoCurrencies().sort(TradeCurrency::compareTo);
            requestPersistence();
        });

        traditionalCurrenciesAsObservable.addListener(this::updateTradeCurrencies);
        cryptoCurrenciesAsObservable.addListener(this::updateTradeCurrencies);
    }

    @Override
    public void readPersisted(Runnable completeHandler) {
        persistenceManager.readPersisted("PreferencesPayload",
                persisted -> {
                    initFromPersistedPreferences(persisted);
                    completeHandler.run();
                },
                () -> {
                    initNewPreferences();
                    completeHandler.run();
                });
    }

    private void initFromPersistedPreferences(PreferencesPayload persisted) {
        prefPayload = persisted;
        GlobalSettings.setLocale(new Locale(prefPayload.getUserLanguage(), prefPayload.getUserCountry().code));
        GlobalSettings.setUseAnimations(prefPayload.isUseAnimations());
        TradeCurrency preferredTradeCurrency = checkNotNull(prefPayload.getPreferredTradeCurrency(), "preferredTradeCurrency must not be null");
        setPreferredTradeCurrency(preferredTradeCurrency);
        setTraditionalCurrencies(prefPayload.getTraditionalCurrencies());
        setCryptoCurrencies(prefPayload.getCryptoCurrencies());
        GlobalSettings.setDefaultTradeCurrency(preferredTradeCurrency);

        // If a user has updated and the field was not set and get set to 0 by protobuf
        // As there is no way to detect that a primitive value field was set we cannot apply
        // a "marker" value like -1 to it. We also do not want to wrap the value in a new
        // proto message as thats too much for that feature... So we accept that if the user
        // sets the value to 0 it will be overwritten by the default at next startup.
        if (prefPayload.getBsqAverageTrimThreshold() == 0) {
            prefPayload.setBsqAverageTrimThreshold(0.05);
        }

        // Reset invalid limits saved by older versions to the most restrictive value.
        double maxPriceDistanceInPercent = prefPayload.getMaxPriceDistanceInPercent();
        if (!(maxPriceDistanceInPercent >= 0 && maxPriceDistanceInPercent <= 1)) {
            prefPayload.setMaxPriceDistanceInPercent(0);
        }

        setupPreferences();
    }

    private void initNewPreferences() {
        prefPayload = new PreferencesPayload();
        String userLanguageFromSettings = readUserLanguageFromSettings();
        prefPayload.setUserLanguage(userLanguageFromSettings != null && !userLanguageFromSettings.isEmpty() ?
                userLanguageFromSettings : GlobalSettings.getLocale().getLanguage());
        prefPayload.setUserCountry(CountryUtil.getDefaultCountry());
        GlobalSettings.setLocale(new Locale(prefPayload.getUserLanguage(), prefPayload.getUserCountry().code));

        TradeCurrency preferredTradeCurrency = CurrencyUtil.getCurrencyByCountryCode("US"); // default fallback option
        try {
            preferredTradeCurrency = CurrencyUtil.getCurrencyByCountryCode(prefPayload.getUserCountry().code);
        } catch (IllegalArgumentException ia) {
            log.warn("Could not determine currency for country {} [{}]", prefPayload.getUserCountry().code, ia.toString());
        }

        prefPayload.setPreferredTradeCurrency(preferredTradeCurrency);
        setTraditionalCurrencies(CurrencyUtil.getMainFiatCurrencies());
        setCryptoCurrencies(CurrencyUtil.getMainCryptoCurrencies());

        BaseCurrencyNetwork baseCurrencyNetwork = Config.baseCurrencyNetwork();
        if ("XMR".equals(baseCurrencyNetwork.getCurrencyCode())) {
            setBlockChainExplorerMainNet(XMR_MAIN_NET_EXPLORERS.get(0));
            setBlockChainExplorerStageNet(XMR_STAGE_NET_EXPLORERS.get(0));
        } else {
            throw new RuntimeException("BaseCurrencyNetwork not defined. BaseCurrencyNetwork=" + baseCurrencyNetwork);
        }

        prefPayload.setDirectoryChooserPath(Utilities.getSystemHomeDirectory());

        prefPayload.setOfferBookChartScreenCurrencyCode(preferredTradeCurrency.getCode());
        prefPayload.setTradeChartsScreenCurrencyCode(preferredTradeCurrency.getCode());
        prefPayload.setBuyScreenFiatCurrencyCode(preferredTradeCurrency.getCode());
        prefPayload.setSellScreenFiatCurrencyCode(preferredTradeCurrency.getCode());
        GlobalSettings.setDefaultTradeCurrency(preferredTradeCurrency);
        setupPreferences();
    }

    private void setupPreferences() {
        persistenceManager.initialize(prefPayload, PersistenceManager.Source.PRIVATE);

        // We don't want to pass Preferences to all popups where the don't show again checkbox is used, so we use
        // that static lookup class to avoid static access to the Preferences directly.
        DontShowAgainLookup.setPreferences(this);

        // set all properties
        useAnimationsProperty.set(prefPayload.isUseAnimations());
        useStandbyModeProperty.set(prefPayload.isUseStandbyMode());
        useSoundForNotificationsProperty.set(prefPayload.isUseSoundForNotifications());
        repeatNotificationSoundSecondsProperty.set(prefPayload.getRepeatNotificationSoundSeconds());
        autoCompleteTradesProperty.set(prefPayload.isAutoCompleteTrades());

        // read the css theme from the unencrypted store, migrating from the encrypted payload on first run
        Integer cssThemeFromSettings = readCssThemeFromSettings();
        int cssTheme = cssThemeFromSettings != null ? cssThemeFromSettings : prefPayload.getCssTheme();
        applyCssTheme(cssTheme);
        writeCssThemeToSettings(cssTheme);

        // mirror the loaded language for the next login, including migration from existing preferences
        writeUserLanguageToSettings(prefPayload.getUserLanguage());


        // if no valid Monero block explorer is set, select the 1st valid Monero block explorer
        ArrayList<BlockChainExplorer> xmrExplorers = getBlockChainExplorers();
        if (getBlockChainExplorer() == null ||
                getBlockChainExplorer().name.length() == 0) {
            setBlockChainExplorer(xmrExplorers.get(0));
        }
        tradeCurrenciesAsObservable.addAll(prefPayload.getTraditionalCurrencies());
        tradeCurrenciesAsObservable.addAll(prefPayload.getCryptoCurrencies());
        dontShowAgainMapAsObservable.putAll(getDontShowAgainMap());

        // Override settings with options if set
        if (config.useTorForXmrOptionSetExplicitly)
            setUseTorForXmr(config.useTorForXmr);

        if (config.useNativeXmrWalletOptionSetExplicitly)
            setUseNativeXmrWallet(config.useNativeXmrWallet);

        // switch to public nodes if no provided nodes available
        boolean isFixedConnection = !"".equals(config.xmrNode) && (!NetworkUtils.isLocalHost(config.xmrNode) || !config.ignoreLocalXmrNode);
        if (!isFixedConnection && getMoneroNodesOptionOrdinal() == XmrNodes.MoneroNodesOption.PROVIDED.ordinal() && xmrNodes.selectPreferredNodes(new XmrNodesSetupPreferences(this)).isEmpty()) {
            log.warn("No provided nodes available, switching to public nodes");
            setMoneroNodesOptionOrdinal(XmrNodes.MoneroNodesOption.PUBLIC.ordinal());
        }

        if (xmrNodesFromOptions != null && !xmrNodesFromOptions.isEmpty()) {
            if (getMoneroNodes() != null && !getMoneroNodes().equals(xmrNodesFromOptions)) {
                log.warn("The Monero node(s) from the program argument and the one(s) persisted in the UI are different. " +
                        "The Monero node(s) {} from the program argument will be used.", xmrNodesFromOptions);
            }
            setMoneroNodes(xmrNodesFromOptions);
            setMoneroNodesOptionOrdinal(XmrNodes.MoneroNodesOption.CUSTOM.ordinal());
        }

        if (prefPayload.getIgnoreDustThreshold() < Restrictions.getMinNonDustOutput().value) {
            setIgnoreDustThreshold(600);
        }

        if (prefPayload.getClearDataAfterDays() < 1) {
            setClearDataAfterDays(Preferences.CLEAR_DATA_AFTER_DAYS_DISABLED);
        }

        // For users from old versions the 4 flags a false but we want to have it true by default
        // PhoneKeyAndToken is also null so we can use that to enable the flags
        if (prefPayload.getPhoneKeyAndToken() == null) {
            setUseSoundForMobileNotifications(true);
            setUseTradeNotifications(true);
            setUseMarketNotifications(true);
            setUsePriceNotifications(true);
        }

        if (prefPayload.getAutoConfirmSettingsList().isEmpty()) {
            List<String> defaultXmrTxProofServices = getDefaultXmrTxProofServices();
            AutoConfirmSettings.getDefault(defaultXmrTxProofServices, "XMR")
                    .ifPresent(xmrAutoConfirmSettings -> {
                        getAutoConfirmSettingsList().add(xmrAutoConfirmSettings);
                    });
        }

        // enable sounds by default for existing clients (protobuf does not express that new field is unset)
        if (!prefPayload.isUseSoundForNotificationsInitialized()) {
            prefPayload.setUseSoundForNotificationsInitialized(true);
            setUseSoundForNotifications(true);
        }

        initialReadDone = true;
        requestPersistence();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // API
    ///////////////////////////////////////////////////////////////////////////////////////////

    public synchronized NetworkSettings getNetworkSettings() {
        return new NetworkSettings(MoneroNodesOption.values()[getMoneroNodesOptionOrdinal()],
                UseTorForXmr.values()[getUseTorForXmrOrdinal()], getMoneroNodes());
    }

    public NetworkSettings getEffectiveNetworkSettings() {
        return effectiveNetworkSettings == null ? getNetworkSettings() : effectiveNetworkSettings;
    }

    public synchronized void captureEffectiveNetworkSettings() {
        if (effectiveNetworkSettings == null) effectiveNetworkSettings = getNetworkSettings();
    }

    public synchronized void setEffectiveMoneroNodesOption(MoneroNodesOption option) {
        applyNodeSettings(option, getEffectiveNetworkSettings().customNodes());
    }

    public synchronized void setCustomNodes(String customNodes) {
        applyNodeSettings(getEffectiveNetworkSettings().nodes(), customNodes);
    }

    public synchronized void applyNodeSettings(MoneroNodesOption nodes, String customNodes) {
        captureEffectiveNetworkSettings();
        synchronized (prefPayload) { // serialization reads both fields, so write them under the payload lock
            prefPayload.setMoneroNodesOptionOrdinal(nodes.ordinal());
            prefPayload.setMoneroNodes(customNodes);
        }
        effectiveNetworkSettings = new NetworkSettings(nodes, effectiveNetworkSettings.tor(), customNodes);
        requestPersistence();
    }

    // check the filter and save atomically before a live node edit
    public synchronized boolean applyNodeSettingsUnlessBlocked(MoneroNodesOption nodes, String customNodes) {
        if (nodes == MoneroNodesOption.PUBLIC && publicMoneroNodesBlocked) return false;
        applyNodeSettings(nodes, customNodes);
        return true;
    }

    public synchronized void restoreNodeSettings(NetworkSettings previous) {
        MoneroNodesOption nodes = previous.nodes() == MoneroNodesOption.PUBLIC && publicMoneroNodesBlocked ?
                MoneroNodesOption.PROVIDED : previous.nodes();
        applyNodeSettings(nodes, previous.customNodes());
    }

    public synchronized void setTorForNextStart(UseTorForXmr tor) {
        captureEffectiveNetworkSettings();
        prefPayload.setUseTorForXmrOrdinal(tor.ordinal());
        requestPersistence();
    }

    public synchronized void setPublicMoneroNodesBlocked(boolean blocked) {
        publicMoneroNodesBlocked = blocked;
        if (!blocked) return;
        captureEffectiveNetworkSettings();
        if (effectiveNetworkSettings.nodes() == MoneroNodesOption.PUBLIC) {
            setEffectiveMoneroNodesOption(MoneroNodesOption.PROVIDED);
        }
        if (getNetworkSettings().nodes() == MoneroNodesOption.PUBLIC) {
            prefPayload.setMoneroNodesOptionOrdinal(MoneroNodesOption.PROVIDED.ordinal());
            requestPersistence();
        }
    }

    public MoneroNodesOption getMoneroNodesOption() {
        return getEffectiveNetworkSettings().nodes();
    }

    public void dontShowAgain(String key, boolean dontShowAgain) {
        prefPayload.getDontShowAgainMap().put(key, dontShowAgain);
        requestPersistence();
        dontShowAgainMapAsObservable.put(key, dontShowAgain);
    }

    public void resetDontShowAgain() {
        prefPayload.getDontShowAgainMap().clear();
        dontShowAgainMapAsObservable.clear();
        requestPersistence();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Setter
    ///////////////////////////////////////////////////////////////////////////////////////////

    public void setUseAnimations(boolean useAnimations) {
        this.useAnimationsProperty.set(useAnimations);
    }

    public void setCssTheme(boolean useDarkMode) {
        this.cssThemeProperty.set(useDarkMode ? 1 : 0);
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // UI settings are kept in the unencrypted StartupSettings store so they can be applied before login
    ///////////////////////////////////////////////////////////////////////////////////////////

    public boolean isUseSoftwareRendering() {
        return config != null && StartupSettings.read(config.appDataDir)
                .getAsOptionalBoolean(CookieKey.USE_SOFTWARE_RENDERING).orElse(false);
    }

    public boolean setUseSoftwareRendering(boolean useSoftwareRendering) {
        if (config == null) return false;
        Cookie updates = new Cookie();
        updates.putAsBoolean(CookieKey.USE_SOFTWARE_RENDERING, useSoftwareRendering);
        return StartupSettings.write(config.appDataDir, updates);
    }

    private void applyCssTheme(int cssTheme) {
        prefPayload.setCssTheme(cssTheme);
        cssThemeProperty.set(cssTheme);
    }

    private Integer readCssThemeFromSettings() {
        if (config == null) return null; // config is stubbed as null in some tests
        return StartupSettings.read(config.appDataDir).getAsOptionalBoolean(CookieKey.CSS_THEME)
                .map(useDarkMode -> useDarkMode ? 1 : 0)
                .orElse(null);
    }

    private void writeCssThemeToSettings(int cssTheme) {
        if (config == null) return; // config is stubbed as null in some tests
        Cookie updates = new Cookie();
        updates.putAsBoolean(CookieKey.CSS_THEME, cssTheme == 1);
        StartupSettings.write(config.appDataDir, updates);
    }

    private String readUserLanguageFromSettings() {
        if (config == null) return null; // config is stubbed as null in some tests
        return StartupSettings.read(config.appDataDir).get(CookieKey.USER_LANGUAGE);
    }

    private void writeUserLanguageToSettings(String userLanguage) {
        if (config == null || userLanguage == null) return;
        Cookie updates = new Cookie();
        updates.put(CookieKey.USER_LANGUAGE, userLanguage);
        StartupSettings.write(config.appDataDir, updates);
    }

    public void addTraditionalCurrency(TraditionalCurrency tradeCurrency) {
        if (!traditionalCurrenciesAsObservable.contains(tradeCurrency))
            traditionalCurrenciesAsObservable.add(tradeCurrency);
    }

    public void removeTraditionalCurrency(TraditionalCurrency tradeCurrency) {
        if (tradeCurrenciesAsObservable.size() > 1) {
            traditionalCurrenciesAsObservable.remove(tradeCurrency);

            if (prefPayload.getPreferredTradeCurrency() != null &&
                    prefPayload.getPreferredTradeCurrency().equals(tradeCurrency))
                setPreferredTradeCurrency(tradeCurrenciesAsObservable.get(0));
        } else {
            log.error("you cannot remove the last currency");
        }
    }

    public void addCryptoCurrency(CryptoCurrency tradeCurrency) {
        if (!cryptoCurrenciesAsObservable.contains(tradeCurrency))
            cryptoCurrenciesAsObservable.add(tradeCurrency);
    }

    public void removeCryptoCurrency(CryptoCurrency tradeCurrency) {
        if (tradeCurrenciesAsObservable.size() > 1) {
            cryptoCurrenciesAsObservable.remove(tradeCurrency);

            if (prefPayload.getPreferredTradeCurrency() != null &&
                    prefPayload.getPreferredTradeCurrency().equals(tradeCurrency))
                setPreferredTradeCurrency(tradeCurrenciesAsObservable.get(0));
        } else {
            log.error("you cannot remove the last currency");
        }
    }

    public void setBlockChainExplorer(BlockChainExplorer blockChainExplorer) {
        if (Config.baseCurrencyNetwork().isMainnet())
            setBlockChainExplorerMainNet(blockChainExplorer);
        else
            setBlockChainExplorerStageNet(blockChainExplorer);
    }

    public void setTacAccepted(boolean tacAccepted) {
        prefPayload.setTacAccepted(tacAccepted);
        requestPersistence();
    }

    public void setTacAcceptedV120(boolean tacAccepted) {
        prefPayload.setTacAcceptedV120(tacAccepted);
        requestPersistence();
    }

    public void setTacAcceptedVersion(int tacAcceptedVersion) {
        prefPayload.setTacAcceptedVersion(tacAcceptedVersion);
        // accepted during startup, before deferred writes are permitted, so persist immediately
        persistenceManager.forcePersistNow();
    }

    public void setBsqAverageTrimThreshold(double bsqAverageTrimThreshold) {
        prefPayload.setBsqAverageTrimThreshold(bsqAverageTrimThreshold);
        requestPersistence();
    }

    public Optional<AutoConfirmSettings> findAutoConfirmSettings(String currencyCode) {
        return prefPayload.getAutoConfirmSettingsList().stream()
                .filter(e -> e.getCurrencyCode().equals(currencyCode))
                .findAny();
    }

    public void setAutoConfServiceAddresses(String currencyCode, List<String> serviceAddresses) {
        findAutoConfirmSettings(currencyCode).ifPresent(e -> {
            e.setServiceAddresses(serviceAddresses);
            requestPersistence();
        });
    }

    public void setAutoConfEnabled(String currencyCode, boolean enabled) {
        findAutoConfirmSettings(currencyCode).ifPresent(e -> {
            e.setEnabled(enabled);
            requestPersistence();
        });
    }

    public void setAutoConfRequiredConfirmations(String currencyCode, int requiredConfirmations) {
        findAutoConfirmSettings(currencyCode).ifPresent(e -> {
            e.setRequiredConfirmations(requiredConfirmations);
            requestPersistence();
        });
    }

    public void setAutoConfTradeLimit(String currencyCode, long tradeLimit) {
        findAutoConfirmSettings(currencyCode).ifPresent(e -> {
            e.setTradeLimit(tradeLimit);
            requestPersistence();
        });
    }

    public void setHideNonAccountPaymentMethods(boolean hideNonAccountPaymentMethods) {
        prefPayload.setHideNonAccountPaymentMethods(hideNonAccountPaymentMethods);
        requestPersistence();
    }

    private void requestPersistence() {
        if (initialReadDone)
            persistenceManager.requestPersistence();
    }

    public void setUserLanguage(@NotNull String userLanguageCode) {
        prefPayload.setUserLanguage(userLanguageCode);
        if (prefPayload.getUserCountry() != null && prefPayload.getUserLanguage() != null)
            GlobalSettings.setLocale(new Locale(prefPayload.getUserLanguage(), prefPayload.getUserCountry().code));
        writeUserLanguageToSettings(userLanguageCode);
        requestPersistence();
    }

    public void setUserCountry(@NotNull Country userCountry) {
        prefPayload.setUserCountry(userCountry);
        if (prefPayload.getUserLanguage() != null)
            GlobalSettings.setLocale(new Locale(prefPayload.getUserLanguage(), userCountry.code));
        requestPersistence();
    }

    public void setPreferredTradeCurrency(TradeCurrency preferredTradeCurrency) {
        if (preferredTradeCurrency != null) {
            prefPayload.setPreferredTradeCurrency(preferredTradeCurrency);
            GlobalSettings.setDefaultTradeCurrency(preferredTradeCurrency);
            requestPersistence();
        }
    }

    public void setUseTorForXmr(Config.UseTorForXmr useTorForXmr) {
        switch (useTorForXmr) {
        case AFTER_SYNC:
            setUseTorForXmrOrdinal(Preferences.UseTorForXmr.AFTER_SYNC.ordinal());
            break;
        case OFF:
            setUseTorForXmrOrdinal(Preferences.UseTorForXmr.OFF.ordinal());
            break;
        case ON:
            setUseTorForXmrOrdinal(Preferences.UseTorForXmr.ON.ordinal());
            break;
        default:
            throw new IllegalArgumentException("Unexpected case: " + useTorForXmr);
        }
    }

    public void setSplitOfferOutput(boolean splitOfferOutput) {
        prefPayload.setSplitOfferOutput(splitOfferOutput);
        requestPersistence();
    }

    public void setUseNativeXmrWallet(boolean useNativeXmrWallet) {
        prefPayload.setUseNativeXmrWallet(useNativeXmrWallet);
        requestPersistence();
    }

    public void setShowOwnOffersInOfferBook(boolean showOwnOffersInOfferBook) {
        prefPayload.setShowOwnOffersInOfferBook(showOwnOffersInOfferBook);
        requestPersistence();
    }

    public void setMaxPriceDistanceInPercent(double maxPriceDistanceInPercent) {
        checkArgument(maxPriceDistanceInPercent >= 0 && maxPriceDistanceInPercent <= 1,
                "Maximum price deviation must be between 0% and 100%");
        prefPayload.setMaxPriceDistanceInPercent(maxPriceDistanceInPercent);
        requestPersistence();
    }

    public void setBackupDirectory(String backupDirectory) {
        prefPayload.setBackupDirectory(backupDirectory);
        requestPersistence();
    }

    public void setAutoSelectArbitrators(boolean autoSelectArbitrators) {
        prefPayload.setAutoSelectArbitrators(autoSelectArbitrators);
        requestPersistence();
    }

    public void setUsePercentageBasedPrice(boolean usePercentageBasedPrice) {
        prefPayload.setUsePercentageBasedPrice(usePercentageBasedPrice);
        requestPersistence();
    }

    public void setTagForPeer(String fullAddress, String tag) {
        prefPayload.getPeerTagMap().put(fullAddress, tag);
        requestPersistence();
    }

    public void setOfferBookChartScreenCurrencyCode(String offerBookChartScreenCurrencyCode) {
        prefPayload.setOfferBookChartScreenCurrencyCode(offerBookChartScreenCurrencyCode);
        requestPersistence();
    }

    public void setBuyScreenFiatCurrencyCode(String buyScreenFiatCurrencyCode) {
        prefPayload.setBuyScreenFiatCurrencyCode(buyScreenFiatCurrencyCode);
        requestPersistence();
    }

    public void setSellScreenFiatCurrencyCode(String sellScreenFiatCurrencyCode) {
        prefPayload.setSellScreenFiatCurrencyCode(sellScreenFiatCurrencyCode);
        requestPersistence();
    }

    public void setBuyScreenCryptoCurrencyCode(String buyScreenCryptoCurrencyCode) {
        prefPayload.setBuyScreenCryptoCurrencyCode(buyScreenCryptoCurrencyCode);
        requestPersistence();
    }

    public void setSellScreenCryptoCurrencyCode(String sellScreenCryptoCurrencyCode) {
        prefPayload.setSellScreenCryptoCurrencyCode(sellScreenCryptoCurrencyCode);
        requestPersistence();
    }

    public void setBuyScreenOtherCurrencyCode(String buyScreenOtherCurrencyCode) {
        prefPayload.setBuyScreenOtherCurrencyCode(buyScreenOtherCurrencyCode);
        requestPersistence();
    }

    public void setSellScreenOtherCurrencyCode(String sellScreenOtherCurrencyCode) {
        prefPayload.setSellScreenOtherCurrencyCode(sellScreenOtherCurrencyCode);
        requestPersistence();
    }

    public void setBuyScreenFiatPaymentMethodId(String buyScreenFiatPaymentMethodId) {
        prefPayload.setBuyScreenFiatPaymentMethodId(buyScreenFiatPaymentMethodId);
        requestPersistence();
    }

    public void setSellScreenFiatPaymentMethodId(String sellScreenFiatPaymentMethodId) {
        prefPayload.setSellScreenFiatPaymentMethodId(sellScreenFiatPaymentMethodId);
        requestPersistence();
    }

    public void setBuyScreenCryptoPaymentMethodId(String buyScreenCryptoPaymentMethodId) {
        prefPayload.setBuyScreenCryptoPaymentMethodId(buyScreenCryptoPaymentMethodId);
        requestPersistence();
    }

    public void setSellScreenCryptoPaymentMethodId(String sellScreenCryptoPaymentMethodId) {
        prefPayload.setSellScreenCryptoPaymentMethodId(sellScreenCryptoPaymentMethodId);
        requestPersistence();
    }

    public void setBuyScreenOtherPaymentMethodId(String buyScreenOtherPaymentMethodId) {
        prefPayload.setBuyScreenOtherPaymentMethodId(buyScreenOtherPaymentMethodId);
        requestPersistence();
    }

    public void setSellScreenOtherPaymentMethodId(String sellScreenOtherPaymentMethodId) {
        prefPayload.setSellScreenOtherPaymentMethodId(sellScreenOtherPaymentMethodId);
        requestPersistence();
    }

    public void setBuyScreenOfferBookSubTabIndex(int buyScreenOfferBookSubTabIndex) {
        prefPayload.setBuyScreenOfferBookSubTabIndex(buyScreenOfferBookSubTabIndex);
        requestPersistence();
    }

    public void setSellScreenOfferBookSubTabIndex(int sellScreenOfferBookSubTabIndex) {
        prefPayload.setSellScreenOfferBookSubTabIndex(sellScreenOfferBookSubTabIndex);
        requestPersistence();
    }

    public void setMarketSelectedTabIndex(int marketSelectedTabIndex) {
        prefPayload.setMarketSelectedTabIndex(marketSelectedTabIndex);
        requestPersistence();
    }

    public void setIgnoreTradersList(List<String> ignoreTradersList) {
        prefPayload.setIgnoreTradersList(ignoreTradersList);
        requestPersistence();
    }

    public void setDirectoryChooserPath(String directoryChooserPath) {
        prefPayload.setDirectoryChooserPath(directoryChooserPath);
        requestPersistence();
    }

    public void setTradeChartsScreenCurrencyCode(String tradeChartsScreenCurrencyCode) {
        prefPayload.setTradeChartsScreenCurrencyCode(tradeChartsScreenCurrencyCode);
        requestPersistence();
    }

    public void setTradeStatisticsTickUnitIndex(int tradeStatisticsTickUnitIndex) {
        prefPayload.setTradeStatisticsTickUnitIndex(tradeStatisticsTickUnitIndex);
        requestPersistence();
    }

    public void setSortMarketCurrenciesNumerically(boolean sortMarketCurrenciesNumerically) {
        prefPayload.setSortMarketCurrenciesNumerically(sortMarketCurrenciesNumerically);
        requestPersistence();
    }

    public synchronized void setMoneroNodes(String moneroNodes) {
        prefPayload.setMoneroNodes(moneroNodes);
        if (effectiveNetworkSettings != null) effectiveNetworkSettings = new NetworkSettings(effectiveNetworkSettings.nodes(), effectiveNetworkSettings.tor(), moneroNodes);
        requestPersistence();
    }

    public void setUseCustomWithdrawalTxFee(boolean useCustomWithdrawalTxFee) {
        prefPayload.setUseCustomWithdrawalTxFee(useCustomWithdrawalTxFee);
        requestPersistence();
    }

    public void setWithdrawalTxFeeInVbytes(long withdrawalTxFeeInVbytes) {
        prefPayload.setWithdrawalTxFeeInVbytes(withdrawalTxFeeInVbytes);
        requestPersistence();
    }

    public void setSecurityDepositAsPercent(double securityDepositAsPercent, PaymentAccount paymentAccount) {
        double max = Restrictions.getMaxSecurityDepositPct();
        double min = Restrictions.getMinSecurityDepositPct();

        if (PaymentAccountUtil.isCryptoCurrencyAccount(paymentAccount))
            prefPayload.setSecurityDepositAsPercentForCrypto(Math.min(max, Math.max(min, securityDepositAsPercent)));
        else
            prefPayload.setSecurityDepositAsPercent(Math.min(max, Math.max(min, securityDepositAsPercent)));
        requestPersistence();
    }

    public void setSelectedPaymentAccountForCreateOffer(@Nullable PaymentAccount paymentAccount) {
        prefPayload.setSelectedPaymentAccountForCreateOffer(paymentAccount);
        requestPersistence();
    }

    public void setTraditionalCurrencies(List<TraditionalCurrency> currencies) {
        traditionalCurrenciesAsObservable.setAll(currencies.stream()
                .map(traditionalCurrency -> new TraditionalCurrency(traditionalCurrency))
                .distinct().collect(Collectors.toList()));
        requestPersistence();
    }

    private void setCryptoCurrencies(List<CryptoCurrency> currencies) {
        cryptoCurrenciesAsObservable.setAll(currencies.stream().distinct().collect(Collectors.toList()));
        requestPersistence();
    }

    private void setBlockChainExplorerStageNet(BlockChainExplorer blockChainExplorerTestNet) {
        prefPayload.setBlockChainExplorerTestNet(blockChainExplorerTestNet);
        requestPersistence();
    }

    private void setBlockChainExplorerMainNet(BlockChainExplorer blockChainExplorerMainNet) {
        prefPayload.setBlockChainExplorerMainNet(blockChainExplorerMainNet);
        requestPersistence();
    }

    public void setResyncSpvRequested(boolean resyncSpvRequested) {
        prefPayload.setResyncSpvRequested(resyncSpvRequested);
        // We call that before shutdown so we dont want a delay here
        requestPersistence();
    }

    public void setBridgeAddresses(List<String> bridgeAddresses) {
        prefPayload.setBridgeAddresses(bridgeAddresses);
        // We call that before shutdown so we dont want a delay here
        persistenceManager.forcePersistNow();
    }

    // Only used from PB but keep it explicit as it may be used from the client and then we want to persist
    public void setPeerTagMap(Map<String, String> peerTagMap) {
        prefPayload.setPeerTagMap(peerTagMap);
        requestPersistence();
    }

    public void setBridgeOptionOrdinal(int bridgeOptionOrdinal) {
        prefPayload.setBridgeOptionOrdinal(bridgeOptionOrdinal);
        persistenceManager.forcePersistNow();
    }

    public void setTorTransportOrdinal(int torTransportOrdinal) {
        prefPayload.setTorTransportOrdinal(torTransportOrdinal);
        persistenceManager.forcePersistNow();
    }

    public void setCustomBridges(String customBridges) {
        prefPayload.setCustomBridges(customBridges);
        persistenceManager.forcePersistNow();
    }

    public synchronized void setUseTorForXmrOrdinal(int useTorForXmrOrdinal) {
        prefPayload.setUseTorForXmrOrdinal(useTorForXmrOrdinal);
        if (effectiveNetworkSettings != null) effectiveNetworkSettings = new NetworkSettings(effectiveNetworkSettings.nodes(), UseTorForXmr.values()[useTorForXmrOrdinal], effectiveNetworkSettings.customNodes());
        requestPersistence();
    }

    public synchronized void setMoneroNodesOptionOrdinal(int moneroNodesOptionOrdinal) {
        prefPayload.setMoneroNodesOptionOrdinal(moneroNodesOptionOrdinal);
        if (effectiveNetworkSettings != null) effectiveNetworkSettings = new NetworkSettings(MoneroNodesOption.values()[moneroNodesOptionOrdinal], effectiveNetworkSettings.tor(), effectiveNetworkSettings.customNodes());
        requestPersistence();
    }

    public void setReferralId(String referralId) {
        prefPayload.setReferralId(referralId);
        requestPersistence();
    }

    public void setPhoneKeyAndToken(String phoneKeyAndToken) {
        prefPayload.setPhoneKeyAndToken(phoneKeyAndToken);
        requestPersistence();
    }

    public void setUseSoundForMobileNotifications(boolean value) {
        prefPayload.setUseSoundForMobileNotifications(value);
        requestPersistence();
    }

    public void setUseTradeNotifications(boolean value) {
        prefPayload.setUseTradeNotifications(value);
        requestPersistence();
    }

    public void setUseMarketNotifications(boolean value) {
        prefPayload.setUseMarketNotifications(value);
        requestPersistence();
    }

    public void setUsePriceNotifications(boolean value) {
        prefPayload.setUsePriceNotifications(value);
        requestPersistence();
    }

    public void setUseStandbyMode(boolean useStandbyMode) {
        this.useStandbyModeProperty.set(useStandbyMode);
    }

    public void setUseSoundForNotifications(boolean useSoundForNotifications) {
        this.useSoundForNotificationsProperty.set(useSoundForNotifications);
    }

    public void setRepeatNotificationSoundSeconds(int repeatNotificationSoundSeconds) {
        this.repeatNotificationSoundSecondsProperty.set(repeatNotificationSoundSeconds);
    }

    public void setAutoCompleteTrades(boolean autoCompleteTrades) {
        this.autoCompleteTradesProperty.set(autoCompleteTrades);
    }

    public void setTakeOfferSelectedPaymentAccountId(String value) {
        prefPayload.setTakeOfferSelectedPaymentAccountId(value);
        requestPersistence();
    }

    public void setIgnoreDustThreshold(int value) {
        prefPayload.setIgnoreDustThreshold(value);
        requestPersistence();
    }

    public void setClearDataAfterDays(int value) {
        prefPayload.setClearDataAfterDays(value);
        requestPersistence();
    }

    public void setShowOffersMatchingMyAccounts(boolean value) {
        prefPayload.setShowOffersMatchingMyAccounts(value);
        requestPersistence();
    }

    public void setShowNoDepositOffers(boolean value) {
        prefPayload.setShowNoDepositOffers(value);
        requestPersistence();
    }

    public void setShowPrivateOffers(boolean value) {
        prefPayload.setShowPrivateOffers(value);
        requestPersistence();
    }

    public void setDenyApiTaker(boolean value) {
        prefPayload.setDenyApiTaker(value);
        requestPersistence();
    }

    public void setDepositAddressesExpanded(boolean value) {
        prefPayload.setDepositAddressesExpanded(value);
        requestPersistence();
    }

    // written before this returns, so secrets which were replaced cannot come back after a crash
    public void setPairingSecrets(String password, String clientKey) {
        String previousPassword = prefPayload.getPairingPassword();
        String previousClientKey = prefPayload.getPairingClientKey();
        prefPayload.setPairingPassword(password);
        prefPayload.setPairingClientKey(clientKey);
        try {
            persistenceManager.persistNowAndWait();
        } catch (RuntimeException e) {
            prefPayload.setPairingPassword(previousPassword); // not written, so the stored secrets stay in effect
            prefPayload.setPairingClientKey(previousClientKey);
            throw e;
        }
    }

    public void setNotifyOnPreRelease(boolean value) {
        prefPayload.setNotifyOnPreRelease(value);
        requestPersistence();
    }

    public void setXmrNodeSettings(XmrNodeSettings settings) {
        prefPayload.setXmrNodeSettings(settings);
        requestPersistence();
    }

    ///////////////////////////////////////////////////////////////////////////////////////////
    // Getter
    ///////////////////////////////////////////////////////////////////////////////////////////

    public BooleanProperty useAnimationsProperty() {
        return useAnimationsProperty;
    }

    public ObservableList<TraditionalCurrency> getTraditionalCurrenciesAsObservable() {
        return traditionalCurrenciesAsObservable;
    }

    public ObservableList<CryptoCurrency> getCryptoCurrenciesAsObservable() {
        return cryptoCurrenciesAsObservable;
    }

    public ObservableList<TradeCurrency> getTradeCurrenciesAsObservable() {
        return tradeCurrenciesAsObservable;
    }

    public ObservableMap<String, Boolean> getDontShowAgainMapAsObservable() {
        return dontShowAgainMapAsObservable;
    }

    public BlockChainExplorer getBlockChainExplorer() {
        BaseCurrencyNetwork baseCurrencyNetwork = Config.baseCurrencyNetwork();
        switch (baseCurrencyNetwork) {
            case XMR_MAINNET:
                return prefPayload.getBlockChainExplorerMainNet();
            case XMR_STAGENET:
                return prefPayload.getBlockChainExplorerTestNet();
            case XMR_LOCAL:
                return prefPayload.getBlockChainExplorerTestNet(); // TODO: no testnet explorer for private testnet
            default:
                throw new RuntimeException("BaseCurrencyNetwork not defined. BaseCurrencyNetwork=" + baseCurrencyNetwork);
        }
    }

    public ArrayList<BlockChainExplorer> getBlockChainExplorers() {
        BaseCurrencyNetwork baseCurrencyNetwork = Config.baseCurrencyNetwork();
        switch (baseCurrencyNetwork) {
            case XMR_MAINNET:
                return XMR_MAIN_NET_EXPLORERS;
            case XMR_STAGENET:
                return XMR_STAGE_NET_EXPLORERS;
            case XMR_LOCAL:
                return XMR_STAGE_NET_EXPLORERS; // TODO: no testnet explorer for private testnet
            default:
                throw new RuntimeException("BaseCurrencyNetwork not defined. BaseCurrencyNetwork=" + baseCurrencyNetwork);
        }
    }

    public boolean showAgain(String key) {
        return !prefPayload.getDontShowAgainMap().containsKey(key) || !prefPayload.getDontShowAgainMap().get(key);
    }

    public UseTorForXmr getUseTorForXmr() {
        return getEffectiveNetworkSettings().tor();
    }

    public boolean isProxyApplied(boolean wasWalletSynced) {
        return getUseTorForXmr() == UseTorForXmr.ON || (getUseTorForXmr() == UseTorForXmr.AFTER_SYNC && wasWalletSynced);
    }

    public boolean getSplitOfferOutput() {
        return prefPayload.isSplitOfferOutput();
    }

    public boolean isDepositAddressesExpanded() {
        return prefPayload.isDepositAddressesExpanded();
    }

    // an explicit option also applies before the preferences are read, which needs an open account
    public boolean isUseNativeXmrWallet() {
        return config.useNativeXmrWalletOptionSetExplicitly ? config.useNativeXmrWallet : prefPayload.isUseNativeXmrWallet();
    }

    public double getSecurityDepositAsPercent(PaymentAccount paymentAccount) {
        double value = PaymentAccountUtil.isCryptoCurrencyAccount(paymentAccount) ?
                prefPayload.getSecurityDepositAsPercentForCrypto() : prefPayload.getSecurityDepositAsPercent();

        if (value < Restrictions.getMinSecurityDepositPct()) {
            value = Restrictions.getMinSecurityDepositPct();
            setSecurityDepositAsPercent(value, paymentAccount);
        }

        return value == 0 ? Restrictions.getDefaultSecurityDepositPct() : value;
    }

    @Override
    @Nullable
    public List<String> getBridgeAddresses() {
        return prefPayload.getBridgeAddresses();
    }

    public List<String> getDefaultXmrTxProofServices() {
        if (config.useLocalhostForP2P) {
            return XMR_TX_PROOF_SERVICES_CLEAR_NET;
        } else {
            return XMR_TX_PROOF_SERVICES;
        }
    }

    public List<String> getDefaultTxBroadcastServices() {
        if (config.useLocalhostForP2P) {
            return TX_BROADCAST_SERVICES_CLEAR_NET;
        } else {
            return TX_BROADCAST_SERVICES;
        }
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Private
    ///////////////////////////////////////////////////////////////////////////////////////////

    private void updateTradeCurrencies(ListChangeListener.Change<? extends TradeCurrency> change) {
        change.next();
        if (change.wasAdded() && change.getAddedSize() == 1 && initialReadDone)
            tradeCurrenciesAsObservable.add(change.getAddedSubList().get(0));
        else if (change.wasRemoved() && change.getRemovedSize() == 1 && initialReadDone)
            tradeCurrenciesAsObservable.remove(change.getRemoved().get(0));

        requestPersistence();
    }

    private interface ExcludesDelegateMethods {
        void setTacAccepted(boolean tacAccepted);

        void setUseNativeXmrWallet(boolean useNativeXmrWallet);

        boolean isUseNativeXmrWallet();

        void setUseAnimations(boolean useAnimations);

        void setCssTheme(int cssTheme);

        void setUserLanguage(String userLanguageCode);

        void setUserCountry(Country userCountry);

        void setPreferredTradeCurrency(TradeCurrency preferredTradeCurrency);

        void setSplitOfferOutput(boolean splitOfferOutput);

        void setShowOwnOffersInOfferBook(boolean showOwnOffersInOfferBook);

        void setMaxPriceDistanceInPercent(double maxPriceDistanceInPercent);

        void setBackupDirectory(String backupDirectory);

        void setAutoSelectArbitrators(boolean autoSelectArbitrators);

        void setUsePercentageBasedPrice(boolean usePercentageBasedPrice);

        void setTagForPeer(String hostName, String tag);

        void setOfferBookChartScreenCurrencyCode(String offerBookChartScreenCurrencyCode);

        void setBuyScreenFiatCurrencyCode(String buyScreenFiatCurrencyCode);

        void setSellScreenFiatCurrencyCode(String sellScreenFiatCurrencyCode);

        void setIgnoreTradersList(List<String> ignoreTradersList);

        void setDirectoryChooserPath(String directoryChooserPath);

        void setTradeChartsScreenCurrencyCode(String tradeChartsScreenCurrencyCode);

        void setBuyScreenFiatPaymentMethodId(String buyScreenFiatPaymentMethodId);

        void setSellScreenFiatPaymentMethodId(String sellScreenFiatPaymentMethodId);

        void setBuyScreenCryptoPaymentMethodId(String buyScreenCryptoPaymentMethodId);

        void setSellScreenCryptoPaymentMethodId(String sellScreenCryptoPaymentMethodId);

        void setBuyScreenOtherPaymentMethodId(String buyScreenOtherPaymentMethodId);

        void setSellScreenOtherPaymentMethodId(String sellScreenOtherPaymentMethodId);

        void setBuyScreenOfferBookSubTabIndex(int buyScreenOfferBookSubTabIndex);

        void setSellScreenOfferBookSubTabIndex(int sellScreenOfferBookSubTabIndex);

        void setMarketSelectedTabIndex(int marketSelectedTabIndex);

        void setTradeStatisticsTickUnitIndex(int tradeStatisticsTickUnitIndex);

        void setSortMarketCurrenciesNumerically(boolean sortMarketCurrenciesNumerically);

        void setMoneroNodes(String moneroNodes);

        void setUseCustomWithdrawalTxFee(boolean useCustomWithdrawalTxFee);

        void setWithdrawalTxFeeInVbytes(long withdrawalTxFeeInVbytes);

        void setSelectedPaymentAccountForCreateOffer(@Nullable PaymentAccount paymentAccount);

        void setPayFeeInXmr(boolean payFeeInXmr);

        void setTraditionalCurrencies(List<TraditionalCurrency> currencies);

        void setCryptoCurrencies(List<CryptoCurrency> currencies);

        void setBlockChainExplorerTestNet(BlockChainExplorer blockChainExplorerTestNet);

        void setBlockChainExplorerMainNet(BlockChainExplorer blockChainExplorerMainNet);

        void setResyncSpvRequested(boolean resyncSpvRequested);

        void setDontShowAgainMap(Map<String, Boolean> dontShowAgainMap);

        void setPeerTagMap(Map<String, String> peerTagMap);

        void setBridgeAddresses(List<String> bridgeAddresses);

        void setBridgeOptionOrdinal(int bridgeOptionOrdinal);

        void setTorTransportOrdinal(int torTransportOrdinal);

        void setCustomBridges(String customBridges);

        void setUseTorForXmrOrdinal(int useTorForXmrOrdinal);

        void setMoneroNodesOptionOrdinal(int moneroNodesOption);

        void setReferralId(String referralId);

        void setPhoneKeyAndToken(String phoneKeyAndToken);

        void setUseSoundForMobileNotifications(boolean value);

        void setUseTradeNotifications(boolean value);

        void setUseMarketNotifications(boolean value);

        void setUsePriceNotifications(boolean value);

        List<String> getBridgeAddresses();

        long getWithdrawalTxFeeInVbytes();

        void setUseStandbyMode(boolean useStandbyMode);

        void setUseSoundForNotifications(boolean useSoundForNotifications);

        void setRepeatNotificationSoundSeconds(int repeatNotificationSoundSeconds);

        void setAutoCompleteTrades(boolean autoCompleteTrades);

        void setTakeOfferSelectedPaymentAccountId(String value);

        void setIgnoreDustThreshold(int value);

        void setBuyerSecurityDepositAsPercent(double buyerSecurityDepositAsPercent);

        double getBuyerSecurityDepositAsPercent();

        void setRpcUser(String value);

        void setRpcPw(String value);

        void setBlockNotifyPort(int value);

        String getRpcUser();

        String getRpcPw();

        int getBlockNotifyPort();

        void setTacAcceptedV120(boolean tacAccepted);

        void setTacAcceptedVersion(int tacAcceptedVersion);

        void setBsqAverageTrimThreshold(double bsqAverageTrimThreshold);

        void setAutoConfirmSettings(AutoConfirmSettings autoConfirmSettings);

        void setHideNonAccountPaymentMethods(boolean hideNonAccountPaymentMethods);

        void setShowOffersMatchingMyAccounts(boolean value);

        void setDenyApiTaker(boolean value);

        void setNotifyOnPreRelease(boolean value);

        void setXmrNodeSettings(XmrNodeSettings settings);
    }
}
