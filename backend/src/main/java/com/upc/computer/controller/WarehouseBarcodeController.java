package com.upc.computer.controller;

import com.upc.computer.common.Result;
import com.upc.computer.config.CoreBusinessAccessInterceptor;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.entity.BarcodeRule;
import com.upc.computer.service.WarehouseBarcodeService;
import com.upc.computer.service.WarehouseLedgerQuery;
import com.upc.computer.service.WarehouseLocationService;
import com.upc.computer.service.WarehouseSlotService;
import com.upc.computer.service.PurchaseService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 仓储条码、批次、扫码接口。 */
@RestController
@RequestMapping("/warehouse")
public class WarehouseBarcodeController {
    @Autowired
    private WarehouseBarcodeService warehouseBarcodeService;
    @Autowired
    private WarehouseLedgerQuery ledger;
    @Autowired
    private WarehouseLocationService warehouseLocationService;
    @Autowired
    private WarehouseSlotService warehouseSlotService;
    @Autowired
    private PurchaseService purchaseService;

    @GetMapping("/inventory/list")
    public Result<Object> inventoryList() {
        return Result.success(warehouseBarcodeService.inventoryList());
    }

    @GetMapping("/inventory/catalog")
    public Result<Object> inventoryCatalog() {
        return Result.success(warehouseBarcodeService.inventoryCatalog());
    }

    @GetMapping("/transactions/list")
    public ResponseEntity<Result<List<Map<String, Object>>>> transactionList() {
        var read = ledger.readPostedTransactions();
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (read.serverId() != null) response.header("X-MES-DB-Server-Id", read.serverId().toString());
        return response.body(Result.success(read.rows()));
    }

    @GetMapping("/barcode/rules")
    public Result<Object> rules() {
        return Result.success(warehouseBarcodeService.rules());
    }

    @PostMapping("/barcode/rules")
    public Result<Object> saveRule(@RequestBody BarcodeRule rule) {
        return Result.success(warehouseBarcodeService.saveRule(rule));
    }

    @PostMapping("/barcode/generate")
    public Result<Object> generate(@RequestBody Map<String, Object> body) {
        String businessType = body != null ? String.valueOf(body.getOrDefault("businessType", "PRODUCT_IN")) : "PRODUCT_IN";
        return Result.success(Map.of("barcodeNo", warehouseBarcodeService.generateBarcode(businessType)));
    }

    @PostMapping("/barcode/scan")
    public Result<Object> scan(@RequestBody Map<String, Object> body,
                               @RequestAttribute(com.upc.computer.config.CoreBusinessAccessInterceptor.SESSION_ATTRIBUTE) com.upc.computer.dto.LoginResponse session) {
        return Result.success(warehouseBarcodeService.scanBarcode(body != null ? body : Map.of(), session.getUsername()));
    }

    @GetMapping("/barcode/list")
    public Result<Object> barcodeList() {
        return Result.success(warehouseBarcodeService.barcodeList());
    }

    @GetMapping("/barcode/trace/{barcodeNo}")
    public Result<Object> trace(@PathVariable String barcodeNo) {
        return Result.success(warehouseBarcodeService.queryBarcodeTrace(barcodeNo));
    }

    @GetMapping("/scan/logs")
    public Result<Object> scanLogs() {
        return Result.success(warehouseBarcodeService.scanLogs());
    }

    @GetMapping("/location-map")
    public Result<Object> locationMap() {
        return Result.success(warehouseLocationService.locationMap());
    }

    @GetMapping("/slots/available")
    public Result<Object> availableSlots(@RequestParam(required = false) String category,
                                         @RequestParam(required = false) String zoneCode) {
        return Result.success(warehouseSlotService.listAvailableSlots(category, zoneCode));
    }

    @GetMapping("/purchase/pending-arrivals")
    public Result<Object> pendingPurchaseArrivals() {
        return Result.success(warehouseSlotService.listPendingPurchaseArrivals());
    }

    @PostMapping("/purchase/confirm-arrival")
    public Result<Void> confirmPurchaseArrival(@RequestBody Map<String, Object> body,
            @RequestAttribute(CoreBusinessAccessInterceptor.SESSION_ATTRIBUTE) LoginResponse actor) {
        Long purchaseOrderId = body.get("purchaseOrderId") != null
                ? Long.valueOf(String.valueOf(body.get("purchaseOrderId"))) : null;
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> assignments = body.get("assignments") instanceof List<?> list
                ? (List<Map<String, Object>>) list : List.of();
        purchaseService.confirmArrivalWithSlots(purchaseOrderId, assignments, actor.getUserId());
        return Result.success();
    }
}
