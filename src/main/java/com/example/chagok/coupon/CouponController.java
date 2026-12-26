package com.example.chagok.coupon;
import java.util.List;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.example.chagok.config.jwt.LoginUser;
import lombok.RequiredArgsConstructor;
@RestController @RequiredArgsConstructor
public class CouponController {
    private final CouponService service;
    @GetMapping("/api/event/coupons")
    public List<CouponService.CouponView> mine(@AuthenticationPrincipal LoginUser user) { return service.mine(user); }
}
