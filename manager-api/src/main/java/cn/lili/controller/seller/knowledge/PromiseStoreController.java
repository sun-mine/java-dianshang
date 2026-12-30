package cn.lili.controller.seller.knowledge;

import cn.lili.common.enums.ResultUtil;
import cn.lili.common.vo.ResultMessage;
import cn.lili.knowledge.Shop;
import cn.lili.modules.knowledge.PromiseService;
import cn.lili.modules.knowledge.PromiseService.Advice;

import io.swagger.v3.oas.annotations.Operation;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/store/knowledge")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "lili.knowledge.enabled", havingValue = "true")
public class PromiseStoreController {
    private final PromiseService service;
    private final Shop shop;

    @Operation(summary = "查询订单行的杯盖补寄承诺与剩余免费次数")
    @GetMapping("/items/{itemSn}/lid-replacement")
    public ResultMessage<Advice> check(@PathVariable String itemSn) {
        return service.check(shop.current().store(), itemSn)
                .map(ResultUtil::data)
                .orElseGet(() -> ResultUtil.error(404, "订单明细不存在或无权查看"));
    }
}
