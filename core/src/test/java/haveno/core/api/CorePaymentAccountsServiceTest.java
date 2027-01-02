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

package haveno.core.api;

import haveno.common.UserThread;
import haveno.core.account.witness.AccountAgeWitnessService;
import haveno.core.payment.PaymentAccount;
import haveno.core.payment.validation.InteracETransferValidator;
import haveno.core.user.User;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class CorePaymentAccountsServiceTest {

    // the desktop reverts an account to its persisted state when the form of the account is left
    @Test
    public void testCreatedAccountKeepsItsNameWhenReverted() {
        User user = mock(User.class);
        when(user.getPaymentAccounts()).thenReturn(Set.of());
        CorePaymentAccountsService service = new CorePaymentAccountsService(mock(CoreAccountService.class),
                mock(AccountAgeWitnessService.class), user, mock(InteracETransferValidator.class));

        PaymentAccount account = service.createCryptoCurrencyPaymentAccount("name", "ETH", "0x52908400098527886E0F7030069857D2E4169EE7", false);
        account.revertChanges();

        assertEquals("name", account.getAccountName());
    }

    @Test
    public void testAccountIsDeletedOnTheUserThread() throws InterruptedException {
        ExecutorService userExecutor = Executors.newSingleThreadExecutor();
        Executor previousExecutor = UserThread.getExecutor();
        UserThread.setExecutor(userExecutor);
        try {
            // bind the user thread identity to the executor so the delete does not run inline on the test thread
            CountDownLatch bound = new CountDownLatch(1);
            UserThread.execute(bound::countDown);
            bound.await();

            User user = mock(User.class);
            PaymentAccount account = mock(PaymentAccount.class, RETURNS_DEEP_STUBS);
            when(user.getPaymentAccount("id")).thenReturn(account);
            AtomicReference<Thread> deletedOn = new AtomicReference<>();
            doAnswer(invocation -> {
                deletedOn.set(Thread.currentThread());
                return null;
            }).when(user).removePaymentAccount(account);
            CorePaymentAccountsService service = new CorePaymentAccountsService(mock(CoreAccountService.class),
                    mock(AccountAgeWitnessService.class), user, mock(InteracETransferValidator.class));

            service.deletePaymentAccount("id");

            assertTrue(UserThread.isUserThread(deletedOn.get()));
        } finally {
            UserThread.setExecutor(previousExecutor);
            userExecutor.shutdownNow();
        }
    }
}
