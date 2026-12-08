package com.erp.formsmanagement.clientportal.service;

import com.erp.api.clientportalmanagement.model.CatalogItem;
import com.erp.api.clientportalmanagement.model.ChangePasswordRequest;
import com.erp.api.clientportalmanagement.model.ClientProfile;
import com.erp.api.clientportalmanagement.model.Company;
import com.erp.api.clientportalmanagement.model.NewOrderRequest;
import com.erp.api.clientportalmanagement.model.OrderRequest;
import com.erp.api.clientportalmanagement.model.PaginatedResultClientOrder;
import com.erp.api.clientportalmanagement.model.PaginatedResultOrderRequest;
import com.erp.api.clientportalmanagement.model.UpdateClientProfileRequest;
import java.util.List;
import java.util.Optional;

public interface ClientPortalService {

  ClientProfile getMyProfile();

  List<Company> getMyCompanies();

  ClientProfile updateMyProfile(UpdateClientProfileRequest request);

  void changeMyPassword(ChangePasswordRequest request);

  PaginatedResultClientOrder getMyOrders(
      Optional<Integer> page,
      Optional<Integer> size,
      Optional<String> sortBy,
      Optional<String> sortDirection);

  List<CatalogItem> getMyCatalog();

  /**
   * The catalog a given party sees. With {@code allItems} false this is exactly what the party's
   * own login is shown; with it true every item is returned, still with the party's own packing
   * where it has one. Used by the office to place an order for a party from the card view.
   */
  List<CatalogItem> getCatalogForParty(Long partyId, boolean allItems);

  OrderRequest submitOrderRequest(NewOrderRequest request);

  PaginatedResultOrderRequest getMyOrderRequests(
      Optional<Integer> page,
      Optional<Integer> size,
      Optional<String> sortBy,
      Optional<String> sortDirection);
}
