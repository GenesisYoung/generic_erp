package com.gsgd.generic_erp.service.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.gsgd.generic_erp.dto.DepartmentDTO;
import com.gsgd.generic_erp.entity.auth.Department;
import com.gsgd.generic_erp.repository.admin.DepartmentRepository;
import com.gsgd.generic_erp.repository.auth.RoleDepartmentRepository;
import com.gsgd.generic_erp.repository.auth.RoleRepository;
import com.gsgd.generic_erp.repository.auth.UserDepartmentRepository;

/** Editing an existing department: rename, value and parent, with validation. */
class DepartmentEditTest {

    private final DepartmentRepository depts = mock(DepartmentRepository.class);
    private final DepartmentManagementService service = new DepartmentManagementService(depts,
            mock(UserDepartmentRepository.class), mock(RoleRepository.class), mock(RoleDepartmentRepository.class));

    private Department existing() {
        return Department.builder().id(5L).deptName("PMC").val(1).build();
    }

    @Test
    void editUpdatesNameValueAndParent() {
        Department d = existing();
        when(depts.findById(5L)).thenReturn(Optional.of(d));

        assertEquals(200, service.saveOrUpdate(new DepartmentDTO(5L, "  Planning ", 2, 3L)).getCode());

        assertEquals("Planning", d.getDeptName());
        assertEquals(2, d.getVal());
        assertEquals(3L, d.getParentId());
        verify(depts).save(d);
    }

    @Test
    void editRejectsBlankName() {
        assertEquals(400, service.saveOrUpdate(new DepartmentDTO(5L, " ", 1, null)).getCode());
        verify(depts, never()).save(any());
    }

    @Test
    void editRejectsMissingDepartment() {
        when(depts.findById(5L)).thenReturn(Optional.empty());
        assertEquals(404, service.saveOrUpdate(new DepartmentDTO(5L, "PMC", 1, null)).getCode());
    }

    @Test
    void editRejectsNameUsedByAnotherDepartment() {
        when(depts.findById(5L)).thenReturn(Optional.of(existing()));
        when(depts.existsByDeptNameIgnoreCaseAndIdNot("Sales", 5L)).thenReturn(true);

        assertEquals(201, service.saveOrUpdate(new DepartmentDTO(5L, "Sales", 1, null)).getCode());
        verify(depts, never()).save(any());
    }

    @Test
    void editRejectsBeingItsOwnParent() {
        when(depts.findById(5L)).thenReturn(Optional.of(existing()));
        assertEquals(400, service.saveOrUpdate(new DepartmentDTO(5L, "PMC", 1, 5L)).getCode());
        verify(depts, never()).save(any());
    }
}
