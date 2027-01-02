package haveno.core.filter;

import haveno.common.app.DevEnv;
import haveno.common.app.Version;
import haveno.common.config.Config;
import haveno.common.crypto.KeyRing;
import haveno.common.crypto.Sig;
import haveno.core.locale.Res;
import haveno.core.provider.ProvidersRepository;
import haveno.core.user.Preferences;
import haveno.core.user.User;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.network.BanFilter;
import haveno.network.p2p.storage.HashMapChangedListener;
import haveno.network.p2p.storage.P2PDataStorage;
import haveno.network.p2p.storage.payload.ProtectedStorageEntry;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bouncycastle.util.encoders.Base64;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static haveno.core.filter.FilterManager.normalizeBannedValue;
import static org.bitcoinj.core.Utils.HEX;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class FilterManagerTest {

    @Test
    public void testNumericIdentifiersIgnoreAllFormatting() {
        assertEquals("1234567890", normalizeBannedValue("123-456-7890"));
        assertEquals("0123456789", normalizeBannedValue("0123 456 789"));
        assertEquals("584121234567", normalizeBannedValue("+58 412 123 45 67"));
        assertEquals("12345678903", normalizeBannedValue("1234.56.78903"));
        assertTrue(normalizeBannedValue("   ").isEmpty()); // blank values never match
        assertNotEquals(normalizeBannedValue("1234567891"), normalizeBannedValue("123-456-7890")); // distinct accounts stay distinct
    }

    @Test
    public void testNonNumericIdentifiersKeepSignificantPunctuation() {
        assertNotEquals(normalizeBannedValue("john.doe@x.com"), normalizeBannedValue("johndoe@x.com")); // distinct mailboxes stay distinct
        assertNotEquals(normalizeBannedValue("john-doe"), normalizeBannedValue("johndoe")); // distinct usernames stay distinct
        assertEquals("john.doe@x.com", normalizeBannedValue(" john.doe@x.com "));
        assertEquals("DE89370400440532013000", normalizeBannedValue("DE89 3704 0044 0532 0130 00")); // whitespace is never significant
        assertEquals("MaríaPérez", normalizeBannedValue("María Pérez")); // letters are preserved, including accents
    }

    @Test
    public void testFormattingVariantsMatchSameAccount() {
        assertTrue(normalizeBannedValue("123-456-7890").equalsIgnoreCase(normalizeBannedValue("1234567890")));
        assertTrue(normalizeBannedValue("DE89 3704 0044 0532 0130 00").equalsIgnoreCase(normalizeBannedValue("de89370400440532013000")));
        assertTrue(normalizeBannedValue("JOHN.DOE@X.COM").equalsIgnoreCase(normalizeBannedValue("john.doe@x.com")));
    }

    @Test
    public void testOnlyFilterInEffectWarnsToUpdate() {
        Res.setBaseCurrencyCode("XMR");
        Res.setBaseCurrencyName("Monero");
        long now = System.currentTimeMillis();
        Filter superseded = signedFilter("99.0.0", now - 1);
        Filter current = signedFilter(Version.VERSION, now);
        assertEquals(0, countUpdateWarnings(List.of(superseded, current), null)); // the superseded filter is applied first
        assertEquals(0, countUpdateWarnings(List.of(current, superseded), null));
        assertEquals(1, countUpdateWarnings(List.of(superseded), null));
        assertEquals(1, countUpdateWarnings(List.of(current), signedFilter("99.0.0", now + 1)));
    }

    // applies the stored filters in the given order as at startup, then a filter added later if given
    private static int countUpdateWarnings(List<Filter> storedFilters, Filter addedFilter) {
        Map<P2PDataStorage.ByteArray, ProtectedStorageEntry> map = new LinkedHashMap<>();
        storedFilters.forEach(filter -> map.put(new P2PDataStorage.ByteArray(new byte[]{(byte) map.size()}), entry(filter)));
        P2PService p2PService = mock(P2PService.class, RETURNS_DEEP_STUBS);
        when(p2PService.getP2PDataStorage().getMap()).thenReturn(map);
        FilterManager filterManager = new FilterManager(p2PService, mock(KeyRing.class), mock(User.class), mock(Preferences.class),
                new Config(), mock(ProvidersRepository.class), mock(BanFilter.class), false, true) {
            @Override
            protected List<String> getPubKeyList() {
                return List.of(DevEnv.DEV_PRIVILEGE_PUB_KEY);
            }
        };
        List<String> warnings = new ArrayList<>();
        filterManager.setFilterWarningHandler(warnings::add);
        filterManager.onAllServicesInitialized();
        if (addedFilter != null) {
            ArgumentCaptor<HashMapChangedListener> listener = ArgumentCaptor.forClass(HashMapChangedListener.class);
            verify(p2PService).addHashSetChangedListener(listener.capture());
            listener.getValue().onAdded(List.of(entry(addedFilter)));
        }
        return warnings.size();
    }

    private static ProtectedStorageEntry entry(Filter filter) {
        ProtectedStorageEntry entry = mock(ProtectedStorageEntry.class);
        when(entry.getProtectedStoragePayload()).thenReturn(filter);
        return entry;
    }

    private static Filter signedFilter(String disableTradeBelowVersion, long creationDate) {
        Filter filter = new Filter(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), false,
                List.of(), disableTradeBelowVersion, List.of(), List.of(), List.of(), List.of(),
                Sig.getPublicKeyBytes(Sig.generateKeyPair().getPublic()), creationDate, null, null, DevEnv.DEV_PRIVILEGE_PUB_KEY,
                List.of(), false, List.of(), Set.of(), false, false);
        ECKey key = ECKey.fromPrivate(HEX.decode(DevEnv.DEV_PRIVILEGE_PRIV_KEY));
        byte[] signature = key.sign(Sha256Hash.of(filter.toProtoMessage().toByteArray())).encodeToDER();
        return Filter.cloneWithSig(filter, new String(Base64.encode(signature), StandardCharsets.UTF_8));
    }
}
