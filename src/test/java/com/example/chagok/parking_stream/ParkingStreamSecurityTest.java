package com.example.chagok.parking_stream;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.SecurityConfig;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import tools.jackson.databind.json.JsonMapper;

class ParkingStreamSecurityTest {
    @Test void enforcesMemberRoleAndReturnsAnUnbufferedBranchStream() throws Exception {
        try (var app = new AnnotationConfigWebApplicationContext()) {
            app.setServletContext(new MockServletContext());
            app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("jwt-test", Map.of(
                    "jwt.secret", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "jwt.expiration-ms", "300000")));
            app.register(TestApplication.class);
            app.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
            var jwt = app.getBean(JwtProvider.class);
            String path = "/api/parking/stream";
            String member = "Bearer " + jwt.createToken(1L, LoginUser.ROLE_MEMBER);
            String admin = "Bearer " + jwt.createToken(1L, LoginUser.ROLE_ADMIN);
            mvc.perform(get(path).param("branchId", "1")).andExpect(status().isUnauthorized());
            mvc.perform(get(path).param("branchId", "1").header("Authorization", admin))
                    .andExpect(status().isForbidden());
            mvc.perform(get(path).param("branchId", "99").header("Authorization", member))
                    .andExpect(status().isNotFound());
            mvc.perform(get(path).param("branchId", "1").header("Authorization", member))
                    .andExpect(status().isOk()).andExpect(request().asyncStarted())
                    .andExpect(header().string("X-Accel-Buffering", "no"))
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().contentTypeCompatibleWith("text/event-stream"));
        }
    }

    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, JwtProvider.class, ParkingStreamController.class, ParkingStreamService.class})
    static class TestApplication {
        @Bean BranchRepository branchRepository() {
            var repository = mock(BranchRepository.class);
            when(repository.existsById(1L)).thenReturn(true);
            return repository;
        }
        @Bean("parkingStreamExecutor") TaskExecutor parkingStreamExecutor() { return Runnable::run; }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
}
