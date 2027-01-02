package uk.gegc.quizmaker.features.billing.infra;

import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.billing.application.StripeProperties;
import uk.gegc.quizmaker.features.billing.domain.model.ProductPack;
import uk.gegc.quizmaker.features.billing.infra.repository.ProductPackRepository;

import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class BillingDataInitializerTest {

    @Test
    void startupLeavesAnExistingPackUntouched() {
        var packs = mock(ProductPackRepository.class);
        var properties = mock(StripeProperties.class);
        when(properties.getPriceSmall()).thenReturn("existing-price");
        when(packs.findByStripePriceId("existing-price")).thenReturn(Optional.of(mock(ProductPack.class)));

        new BillingDataInitializer(packs, properties).run();

        verify(packs).findByStripePriceId("existing-price");
        verify(packs, times(2)).count();
        verifyNoMoreInteractions(packs);
    }
}
