package com.onlineshopping.product.mapper;

import com.onlineshopping.product.dto.CategoryResponse;
import com.onlineshopping.product.dto.ProductResponse;
import com.onlineshopping.product.entity.Category;
import com.onlineshopping.product.entity.Product;
import org.springframework.stereotype.Component;

@Component
public class ProductMapper {
    public CategoryResponse toResponse(Category category) {
        return new CategoryResponse(category.getId(), category.getName(), category.getDescription());
    }

    public ProductResponse toResponse(Product product) {
        return new ProductResponse(product.getId(), product.getSku(), product.getName(), product.getDescription(),
                product.getPrice(), product.isActive(), toResponse(product.getCategory()),
                product.getCreatedAt(), product.getUpdatedAt());
    }
}
