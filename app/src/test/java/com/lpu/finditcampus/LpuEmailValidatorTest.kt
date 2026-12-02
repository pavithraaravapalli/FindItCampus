package com.lpu.finditcampus

import com.lpu.finditcampus.core.validation.LpuEmailValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LpuEmailValidatorTest {

    @Before
    fun setup() {
        LpuEmailValidator.disableDevTesting()
        LpuEmailValidator.setAllowedDomains(listOf("lpu.in", "lpu.co.in", "lovelyuniversity.in"))
    }

    @Test
    fun testValidEmailFormat() {
        assertTrue(LpuEmailValidator.isValidEmailFormat("student@lpu.in"))
        assertTrue(LpuEmailValidator.isValidEmailFormat("harshit.123@lpu.co.in"))
        assertFalse(LpuEmailValidator.isValidEmailFormat("invalid-email"))
        assertFalse(LpuEmailValidator.isValidEmailFormat(""))
        assertFalse(LpuEmailValidator.isValidEmailFormat("student@"))
    }

    @Test
    fun testApprovedLpuDomains() {
        assertTrue(LpuEmailValidator.isPermittedStudentEmail("student@lpu.in"))
        assertTrue(LpuEmailValidator.isPermittedStudentEmail("faculty@lpu.co.in"))
        assertTrue(LpuEmailValidator.isPermittedStudentEmail("staff@cse.lpu.in"))
        assertTrue(LpuEmailValidator.isPermittedStudentEmail("admin@lovelyuniversity.in"))
    }

    @Test
    fun testRejectedExternalDomains() {
        assertFalse(LpuEmailValidator.isPermittedStudentEmail("user@gmail.com"))
        assertFalse(LpuEmailValidator.isPermittedStudentEmail("user@yahoo.com"))
        assertFalse(LpuEmailValidator.isPermittedStudentEmail("user@outlook.com"))
    }

    @Test
    fun testConfigurableDomains() {
        LpuEmailValidator.setAllowedDomains(listOf("customcampus.edu"))
        assertTrue(LpuEmailValidator.isPermittedStudentEmail("test@customcampus.edu"))
        assertFalse(LpuEmailValidator.isPermittedStudentEmail("test@lpu.in"))
    }
}
