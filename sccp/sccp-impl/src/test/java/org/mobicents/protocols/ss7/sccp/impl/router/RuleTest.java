/*
 * TeleStax, Open Source Cloud Communications  Copyright 2012.
 * and individual contributors
 * by the @authors tag. See the copyright.txt in the distribution for a
 * full listing of individual contributors.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */

package org.mobicents.protocols.ss7.sccp.impl.router;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import javolution.xml.XMLBinding;
import javolution.xml.XMLObjectReader;
import javolution.xml.XMLObjectWriter;

import org.mobicents.protocols.ss7.indicator.GlobalTitleIndicator;
import org.mobicents.protocols.ss7.indicator.NatureOfAddress;
import org.mobicents.protocols.ss7.indicator.NumberingPlan;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.LoadSharingAlgorithm;
import org.mobicents.protocols.ss7.sccp.OriginationType;
import org.mobicents.protocols.ss7.sccp.RuleType;
import org.mobicents.protocols.ss7.sccp.parameter.GT0100;
import org.mobicents.protocols.ss7.sccp.parameter.GlobalTitle;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.junit.AfterClass;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Before;
import org.junit.Test;

/**
 * @author amit bhayani
 * @author kulikov
 */
public class RuleTest {
    private final static String RULE = "1;pattern(ROUTING_BASED_ON_GLOBAL_TITLE#tt= #np= #noa=NATIONAL#digits=9023629581#ssn= #dpc=0#dpcProhibited=false);translation(ROUTING_BASED_ON_GLOBAL_TITLE#tt= #np= #noa=INTERNATIONAL#digits=79023629581#ssn= #dpc=345#dpcProhibited=false);\n";

    XMLBinding binding = new XMLBinding();

    public RuleTest() {
    }

    @BeforeClass
    public static void setUpClass() throws Exception {
    }

    @AfterClass
    public static void tearDownClass() throws Exception {
    }

    @Before
    public void setUp() {
        binding.setClassAttribute("type");
    }

    @After
    public void tearDown() {
    }

    @Test
    public void testTranslate1() throws Exception {

        // Match digits 123456789 and replace with PC and SSN. It removes the GT
        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "123456789"), 0);
        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 123, GlobalTitle.getInstance("-"), 8);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "R");
        rule.setPrimaryAddressId(1);

        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "123456789"), 0);

        assertTrue(rule.matches(address, false));

        SccpAddress translatedAddress = rule.translate(address, primaryAddress);

        assertEquals(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, translatedAddress.getAddressIndicator().getRoutingIndicator());
        assertEquals(GlobalTitleIndicator.NO_GLOBAL_TITLE_INCLUDED, translatedAddress.getAddressIndicator().getGlobalTitleIndicator());
        assertEquals(123, translatedAddress.getSignalingPointCode());
        assertEquals(8, translatedAddress.getSubsystemNumber());
        assertNull(translatedAddress.getGlobalTitle());
    }

    @Test
    public void testTranslate2() throws Exception {
        // Match a seven digit number starting "123", followed by any three
        // digits, then "7".

        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "123/???/7"), 0);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance(1, "333/---/4"), 0);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "R/K/R");
        rule.setPrimaryAddressId(1);

        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "1234567"), 0);

        assertTrue(rule.matches(address, false));

        SccpAddress translatedAddress = rule.translate(address, primaryAddress);

        assertEquals(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, translatedAddress.getAddressIndicator().getRoutingIndicator());
        assertEquals(GlobalTitleIndicator.GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_ONLY, translatedAddress.getAddressIndicator().getGlobalTitleIndicator());
        assertEquals(123, translatedAddress.getSignalingPointCode());
        assertEquals(0, translatedAddress.getSubsystemNumber());
        assertEquals("3334564", translatedAddress.getGlobalTitle().getDigits());
    }

    @Test
    public void testTranslate3() throws Exception {
        // Match "441425", followed by any digits Remove the first six digits.
        // Keep any following digits in the Input. Add a PC(123) & SSN (8).

        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "441425/*"), 0);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance("-/-"), 8);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "R/K");
        rule.setPrimaryAddressId(1);

        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "4414257897897"), 0);

        assertTrue(rule.matches(address, false));

        SccpAddress translatedAddress = rule.translate(address, primaryAddress);

        assertEquals(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, translatedAddress.getAddressIndicator().getRoutingIndicator());
        assertEquals(GlobalTitleIndicator.GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_ONLY, translatedAddress.getAddressIndicator().getGlobalTitleIndicator());
        assertEquals(123, translatedAddress.getSignalingPointCode());
        assertEquals(8, translatedAddress.getSubsystemNumber());
        assertEquals("7897897", translatedAddress.getGlobalTitle().getDigits());
    }

    /** Field rule: GTs with the routing prefix d0 go to one destination, the prefix is kept. */
    @Test
    public void hexPrefixIsMatchedAndKept() throws Exception {
        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "d0/*"), 0);
        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance("-/-"), 0);
        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "K/K");
        rule.setPrimaryAddressId(1);
        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "d0199900000123"), 6);

        assertTrue(rule.matches(address, false));
        assertEquals("d0199900000123", rule.translate(address, primaryAddress).getGlobalTitle().getDigits());

        SccpAddress withoutPrefix = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "199900000123"), 6);
        assertFalse(rule.matches(withoutPrefix, false));
    }

    @Test
    public void testTranslate4() throws Exception {
        // Match any digits keep the digits in the and add a PC(123) & SSN (8).

        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "*"), 0);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 123, GlobalTitle.getInstance("-"), 8);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "K");
        rule.setPrimaryAddressId(1);

        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "4414257897897"), 0);

        assertTrue(rule.matches(address, false));

        SccpAddress translatedAddress = rule.translate(address, primaryAddress);

        assertEquals(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, translatedAddress.getAddressIndicator().getRoutingIndicator());
        assertEquals(GlobalTitleIndicator.GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_ONLY, translatedAddress.getAddressIndicator().getGlobalTitleIndicator());
        assertEquals(123, translatedAddress.getSignalingPointCode());
        assertEquals(8, translatedAddress.getSubsystemNumber());
        assertEquals("4414257897897", translatedAddress.getGlobalTitle().getDigits());
    }

    @Test
    public void testTranslate5() throws Exception {
        // Match any digits keep the digits in the and add a PC(123) & SSN (8).

        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(0, NumberingPlan.valueOf(1),
                NatureOfAddress.valueOf(4), "*"), 6);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 6045, GlobalTitle.getInstance("-"), 6);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "K");
        rule.setPrimaryAddressId(1);

        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(0, NumberingPlan.valueOf(1),
                NatureOfAddress.valueOf(4), "4414257897897"), 6);

        assertTrue(rule.matches(address, false));

        SccpAddress translatedAddress = rule.translate(address, primaryAddress);

        assertEquals(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, translatedAddress.getAddressIndicator().getRoutingIndicator());
        assertEquals(GlobalTitleIndicator.GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_NUMBERING_PLAN_ENCODING_SCHEME_AND_NATURE_OF_ADDRESS, translatedAddress.getAddressIndicator().getGlobalTitleIndicator());
        assertEquals(6045, translatedAddress.getSignalingPointCode());
        assertEquals(6, translatedAddress.getSubsystemNumber());
        assertEquals("4414257897897", translatedAddress.getGlobalTitle().getDigits());

        GT0100 gt = (GT0100) translatedAddress.getGlobalTitle();
        assertEquals(0, gt.getTranslationType());
        assertEquals(NumberingPlan.ISDN_TELEPHONY, gt.getNumberingPlan());
        assertEquals(NatureOfAddress.INTERNATIONAL, gt.getNatureOfAddress());
    }

    @Test
    public void testTranslate6() throws Exception {
        // Match any GT Digits, keep the SSN from original address and add PC 123

        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "*"), 0);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance(1, "-"), 0);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "K");
        rule.setPrimaryAddressId(1);

        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "1234567"), 8);

        assertTrue(rule.matches(address, false));

        SccpAddress translatedAddress = rule.translate(address, primaryAddress);

        assertEquals(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, translatedAddress.getAddressIndicator().getRoutingIndicator());
        assertEquals(GlobalTitleIndicator.GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_ONLY, translatedAddress.getAddressIndicator().getGlobalTitleIndicator());
        assertEquals(123, translatedAddress.getSignalingPointCode());
        assertEquals(8, translatedAddress.getSubsystemNumber());
        assertEquals("1234567", translatedAddress.getGlobalTitle().getDigits());
    }

    @Test
    public void testTranslate7() throws Exception {
        // The case when address length is less then size

        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "555"), 0);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance(1, "-"), 0);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "K");
        rule.setPrimaryAddressId(1);

        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "55"), 8);

        // TODO: the exception is here
        assertFalse(rule.matches(address, false));
    }

    @Test
    public void testTranslate8() throws Exception {
        // Some bad pattern

        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "*/5555"), 0);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance(1, "-/-"), 0);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "K/K");
        rule.setPrimaryAddressId(1);

        SccpAddress address = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "222"), 8);

        assertTrue(rule.matches(address, false));

        // TODO: the exception is here
        SccpAddress translatedAddress = rule.translate(address, primaryAddress);

        assertEquals(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, translatedAddress.getAddressIndicator().getRoutingIndicator());
        assertEquals(GlobalTitleIndicator.GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_ONLY, translatedAddress.getAddressIndicator().getGlobalTitleIndicator());
        assertEquals(123, translatedAddress.getSignalingPointCode());
        assertEquals(8, translatedAddress.getSubsystemNumber());
        assertEquals("222", translatedAddress.getGlobalTitle().getDigits());
    }

    @Test
    public void testSerialization() throws Exception {
        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "441425/*"), 0);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance("-/-"), 8);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "R/K");
        rule.setPrimaryAddressId(1);

        // Writes
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        XMLObjectWriter writer = XMLObjectWriter.newInstance(output);
        writer.setIndentation("\t"); // Optional (use tabulation for
        // indentation).
        writer.write(rule, "Rule", RuleImpl.class);
        writer.close();

        System.out.println(output.toString());

        ByteArrayInputStream input = new ByteArrayInputStream(output.toByteArray());
        XMLObjectReader reader = XMLObjectReader.newInstance(input);
        RuleImpl aiOut = reader.read("Rule", RuleImpl.class);

        assertNotNull(aiOut);

    }

    /**
     * Test of toString method, of class Rule.
     */
    @Test
    public void testToString() {
        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "123/???/7"), 0);

        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance(1, "333/---/4"), 0);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "R/K/R");
        rule.setPrimaryAddressId(1);
        rule.setSecondaryAddressId(2);

        System.out.println(rule.toString());

        // assertEquals(RULE, rule.toString());
    }

    @Test
    public void testMatchWildcardAfterDeserialization() throws Exception {
        // Pattern with wildcard components to test patternDigitsChars caching after XML roundtrip
        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "123/???/7"), 0);
        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 123, GlobalTitle.getInstance(1, "333/---/4"), 0);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "R/K/R");
        rule.setPrimaryAddressId(1);
        assertTrue(rule.matches(new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "1234567"), 0), false));

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        XMLObjectWriter writer = XMLObjectWriter.newInstance(output);
        writer.setIndentation("\t");
        writer.write(rule, "Rule", RuleImpl.class);
        writer.close();

        ByteArrayInputStream input = new ByteArrayInputStream(output.toByteArray());
        XMLObjectReader reader = XMLObjectReader.newInstance(input);
        RuleImpl deserialized = reader.read("Rule", RuleImpl.class);
        assertNotNull(deserialized);

        // Test wildcard matching after deserialization
        assertTrue(deserialized.matches(new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "1234567"), 0), false));
        assertFalse(deserialized.matches(new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "9999999"), 0), false));

        // Test translation after deserialization with the wildcard rule
        SccpAddress translated = deserialized.translate(
                new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "1234567"), 0),
                primaryAddress);
        assertNotNull(translated);
        assertEquals(123, translated.getSignalingPointCode());
        assertEquals("3334564", translated.getGlobalTitle().getDigits());
    }

    @Test
    public void testMatchAfterDeserialization() throws Exception {
        SccpAddress pattern = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "90555"), 0);
        SccpAddress primaryAddress = new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, 123, GlobalTitle.getInstance("-"), 8);

        RuleImpl rule = new RuleImpl(RuleType.Solitary, LoadSharingAlgorithm.Undefined, OriginationType.ALL, pattern, "R");
        rule.setPrimaryAddressId(1);
        assertTrue(rule.matches(new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "90555"), 0), false));

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        XMLObjectWriter writer = XMLObjectWriter.newInstance(output);
        writer.setIndentation("\t");
        writer.write(rule, "Rule", RuleImpl.class);
        writer.close();

        ByteArrayInputStream input = new ByteArrayInputStream(output.toByteArray());
        XMLObjectReader reader = XMLObjectReader.newInstance(input);
        RuleImpl deserialized = reader.read("Rule", RuleImpl.class);
        assertNotNull(deserialized);

        assertTrue(deserialized.matches(new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "90555"), 0), false));
        assertFalse(deserialized.matches(new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "99999"), 0), false));

        SccpAddress translated = deserialized.translate(
                new SccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, 0, GlobalTitle.getInstance(1, "90555"), 0),
                primaryAddress);
        assertNotNull(translated);
        assertEquals(123, translated.getSignalingPointCode());
        assertEquals(8, translated.getSubsystemNumber());
    }
}