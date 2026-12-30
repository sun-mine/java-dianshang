package cn.lili.controller.seller.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import cn.lili.common.exception.ServiceException;
import cn.lili.knowledge.Shop;
import cn.lili.modules.knowledge.PromiseService;

import org.junit.jupiter.api.Test;

class PromiseStoreControllerTest {
    private final PromiseService service = mock(PromiseService.class);
    private final Shop shop = mock(Shop.class);
    private final PromiseStoreController controller = new PromiseStoreController(service, shop);

    @Test
    void rejectsMissingStore() {
        when(shop.current()).thenThrow(new ServiceException("未登录"));
        assertThrows(ServiceException.class, () -> controller.check("L1"));
        verifyNoInteractions(service);
    }

    @Test
    void usesSessionAndHidesUnavailableItem() {
        when(shop.current()).thenReturn(new Shop.Staff("A", "1", "agent", "A"));
        var response = controller.check("L5");
        verify(service).check("A", "L5");
        assertThat(response.getCode()).isEqualTo(404);
        assertThat(response.getResult()).isNull();
    }
}
