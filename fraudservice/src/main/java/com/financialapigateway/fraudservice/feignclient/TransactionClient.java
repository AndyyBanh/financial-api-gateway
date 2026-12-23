package com.financialapigateway.fraudservice.feignclient;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "transaction-client", url = "${services.transaction-service.url}")
public interface TransactionClient {

    @GetMapping("/internal/v1/transactions/count")
    long countSentTransactionsSince(@RequestParam(required = true) String senderId,
                                    @RequestParam(required = true) String since);
}
