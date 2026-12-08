package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItemView;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEquipmentService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * La seleccion de equipamiento detras de la cadena de seguridad real: solo un
 * alumno, y siempre sobre su propia cuenta, porque la ruta es /me. El caso de
 * uso es un doble; su regla tiene su propio test.
 */
@SpringBootTest(properties = {"app.inventory.equipment.enabled=true"})
class InventoryEquipmentControllerSecurityTest {

    private static final String COURSE = "11111111-1111-1111-1111-111111111111";
    private static final String PATH =
            "/api/accounting/courses/" + COURSE + "/accounts/me/items/equipped";
    private static final String STUDENT = "00000000-0000-4000-8000-0000000000a1";
    private static final UUID ITEM = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID OTHER_ITEM = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private InventoryEquipmentService equipment;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void aStudentConfirmsTheSelectionAndReadsTheResultInSnakeCase() throws Exception {
        List<EquipSelectionItem> selection = List.of(new EquipSelectionItem(ITEM, EquipmentRow.THEORETICAL));
        when(equipment.replaceMySelection(COURSE, selection))
                .thenReturn(new EquipSelectionResponse(List.of(ITEM), selection, List.of(OTHER_ITEM),
                        List.of(RejectedItemView.of(OTHER_ITEM, ItemRejectionReason.ITEM_NOT_AVAILABLE))));

        mvc.perform(asStudent("{\"items\": [{\"item_instance_id\": \"" + ITEM + "\", \"row\": \"THEORETICAL\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipped[0]").value(ITEM.toString()))
                .andExpect(jsonPath("$.items[0].item_instance_id").value(ITEM.toString()))
                .andExpect(jsonPath("$.items[0].row").value("THEORETICAL"))
                .andExpect(jsonPath("$.unequipped[0]").value(OTHER_ITEM.toString()))
                .andExpect(jsonPath("$.rejected[0].item_instance_id").value(OTHER_ITEM.toString()))
                .andExpect(jsonPath("$.rejected[0].reason").value("ITEM_NOT_AVAILABLE"))
                .andExpect(jsonPath("$.rejected[0].code").value("ACCOUNTING_ITEM_NOT_AVAILABLE"))
                .andExpect(jsonPath("$.rejected[0].itemInstanceId").doesNotExist());
    }

    @Test
    void aDuplicateEffectRejectionUsesTheStableCode() throws Exception {
        List<EquipSelectionItem> selection = List.of(new EquipSelectionItem(ITEM, EquipmentRow.PRACTICAL),
                new EquipSelectionItem(OTHER_ITEM, EquipmentRow.PRACTICAL));
        when(equipment.replaceMySelection(COURSE, selection))
                .thenReturn(new EquipSelectionResponse(List.of(ITEM), List.of(selection.get(0)), List.of(),
                        List.of(RejectedItemView.of(OTHER_ITEM, ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW))));

        mvc.perform(asStudent("{\"items\": [{\"item_instance_id\": \"" + ITEM + "\", \"row\": \"PRACTICAL\"},"
                        + "{\"item_instance_id\": \"" + OTHER_ITEM + "\", \"row\": \"PRACTICAL\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rejected[0].reason").value("DUPLICATE_EFFECT_IN_ROW"))
                .andExpect(jsonPath("$.rejected[0].code").value("ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW"));
    }

    @Test
    void anEmptySelectionIsAValidRequest() throws Exception {
        when(equipment.replaceMySelection(COURSE, List.of()))
                .thenReturn(new EquipSelectionResponse(List.of(), List.of(), List.of(ITEM), List.of()));

        mvc.perform(asStudent("{\"items\": []}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unequipped[0]").value(ITEM.toString()));
    }

    @Test
    void theSelectionIsReadOnlyInSnakeCase() throws Exception {
        // En camelCase la clave se ignora y @NotNull corta.
        mvc.perform(asStudent("{\"items\": [{\"itemInstanceId\": \"" + ITEM + "\", \"row\": \"PRACTICAL\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        verifyNoInteractions(equipment);
    }

    @Test
    void theOldBodyWithoutRowsIsRejected() throws Exception {
        mvc.perform(asStudent("{\"item_instance_ids\": [\"" + ITEM + "\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.validation_errors.items").exists());
        verifyNoInteractions(equipment);
    }

    @Test
    void anItemWithoutRowIsRejected() throws Exception {
        mvc.perform(asStudent("{\"items\": [{\"item_instance_id\": \"" + ITEM + "\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        verifyNoInteractions(equipment);
    }

    @Test
    void anUnknownRowIsABadRequest() throws Exception {
        mvc.perform(asStudent("{\"items\": [{\"item_instance_id\": \"" + ITEM + "\", \"row\": \"EXAMS\"}]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(equipment);
    }

    @Test
    void aSelectionOverTheLimitIsRejected() throws Exception {
        String ids = Stream.generate(UUID::randomUUID).limit(51)
                .map(id -> "{\"item_instance_id\": \"" + id + "\", \"row\": \"PRACTICAL\"}")
                .collect(Collectors.joining(","));

        mvc.perform(asStudent("{\"items\": [" + ids + "]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        verifyNoInteractions(equipment);
    }

    @Test
    void anInactiveAccountCannotEquip() throws Exception {
        when(equipment.replaceMySelection(anyString(), any()))
                .thenThrow(new AccountInactiveException(UUID.randomUUID()));

        mvc.perform(asStudent(body(ITEM)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ACCOUNT_INACTIVE"))
                .andExpect(jsonPath("$.message").value("Account is inactive"));
    }

    @Test
    void nobodyElseEquips() throws Exception {
        for (String role : new String[] {"PROFESOR", "GESTOR", "ADMIN"}) {
            mvc.perform(asUser(STUDENT, role, body(ITEM))).andExpect(status().isForbidden());
        }
        mvc.perform(asService(body(ITEM))).andExpect(status().isForbidden());
        verifyNoInteractions(equipment);
    }

    @Test
    void anAnonymousCallerIsUnauthenticated() throws Exception {
        mvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content(body(ITEM)))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"));
        verifyNoInteractions(equipment);
    }

    private static String body(UUID... ids) {
        String list = Stream.of(ids).map(id -> "{\"item_instance_id\": \"" + id + "\", \"row\": \"PRACTICAL\"}")
                .collect(Collectors.joining(","));
        return "{\"items\": [" + list + "]}";
    }

    private static MockHttpServletRequestBuilder asStudent(String body) {
        return asUser(STUDENT, "ALUMNO", body);
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String body) {
        return put(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId)
                .header("X-User-Roles", roles);
    }

    private static MockHttpServletRequestBuilder asService(String body) {
        return put(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Principal-Type", "service").header("X-Service-Id", "roadmap-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS,accounting.account.read");
    }
}
