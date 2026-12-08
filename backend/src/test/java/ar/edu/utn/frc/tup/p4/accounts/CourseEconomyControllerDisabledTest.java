package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With app.accounts.queries-enabled off the economy routes do not exist: 404, like the other account queries. */
@SpringBootTest(classes = CourseEconomyControllerTest.Web.class, properties = "app.accounts.queries-enabled=false")
@AutoConfigureMockMvc
class CourseEconomyControllerDisabledTest {

    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private CourseEconomyService economy;

    @Test
    void everyRouteIs404WithTheFlagOff() throws Exception {
        mvc.perform(CourseEconomyControllerTest.admin(get(CourseEconomyControllerTest.SUMMARY, "course-1")))
                .andExpect(status().isNotFound());
        mvc.perform(CourseEconomyControllerTest.admin(get(CourseEconomyControllerTest.TIMELINE, "course-1")))
                .andExpect(status().isNotFound());
        mvc.perform(CourseEconomyControllerTest.admin(get(CourseEconomyControllerTest.PLATFORM_SUMMARY)))
                .andExpect(status().isNotFound());

        verifyNoInteractions(economy);
    }
}
