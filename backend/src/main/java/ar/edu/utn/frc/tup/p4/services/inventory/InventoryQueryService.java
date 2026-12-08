package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryPageResponse;

import java.util.List;

/**
 * Read-only inventory queries. Each method authorizes the caller before it
 * reads anything, so a denied request never reveals whether data exists.
 * Reads take no lock and never write.
 */
public interface InventoryQueryService {

    /** Page size used when the caller gives none. */
    int DEFAULT_PAGE_SIZE = 20;
    /** Largest page size a caller may ask for. */
    int MAX_PAGE_SIZE = 100;

    /**
     * Returns the inventory of the authenticated student. The student is the
     * caller, taken from the platform identity and never from a parameter.
     * @param courseId external cohort identifier
     * @return the student's items in any state, newest first
     */
    default InventoryResponse getMyInventory(String courseId) {
        return getMyInventory(courseId, List.of());
    }

    /**
     * Inventory of the authenticated student in the given states.
     * @param courseId external cohort identifier
     * @param statuses states to list; empty for every one but REVOKED
     * @return the student's items in those states, newest first
     */
    InventoryResponse getMyInventory(String courseId, List<String> statuses);

    /**
     * Returns the inventory of one student. Only an administrator may ask.
     * @param studentId external student identifier
     * @param courseId external cohort identifier
     * @return the student's items in any state, newest first
     */
    default InventoryResponse getInventory(String studentId, String courseId) {
        return getInventory(studentId, courseId, List.of());
    }

    /**
     * Inventory of one student in the given states; administrators only.
     * @param studentId external student identifier
     * @param courseId external cohort identifier
     * @param statuses states to list; empty for every one but REVOKED
     * @return the student's items in those states, newest first
     */
    InventoryResponse getInventory(String studentId, String courseId, List<String> statuses);

    /**
     * Returns a page of a student's item history; administrators only.
     * @param studentId external student identifier
     * @param courseId external cohort identifier
     * @param page zero-based page number
     * @param size page size, from 1 to {@link #MAX_PAGE_SIZE}
     * @return the page, newest first
     */
    ItemHistoryPageResponse getItemHistory(String studentId, String courseId, int page, int size);

    /**
     * Returns lives, available coins and items of a student for Roadmap. A
     * service or an administrator may ask for any student; a student only for
     * their own. The caller is authorized before anything is read.
     * @param studentId external student identifier
     * @param courseId external cohort identifier
     * @return lives, available balance and the items in any state
     */
    EquipSummaryResponse getEquipSummary(String studentId, String courseId);
}
