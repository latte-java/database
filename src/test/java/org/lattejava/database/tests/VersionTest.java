package org.lattejava.database.tests;

import java.util.ArrayList;
import java.util.List;

import org.lattejava.database.migration.Version;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

public class VersionTest {
  @Test
  public void parse_valid() {
    assertEquals(Version.parse("1.36.3"), new Version(1, 36, 3, null));
    assertEquals(Version.parse("0.0.0"), new Version(0, 0, 0, null));
    assertEquals(Version.parse("2.0.0-beta.1"), new Version(2, 0, 0, "beta.1"));
    assertEquals(Version.parse("1.0.0-alpha-2.x.7"), new Version(1, 0, 0, "alpha-2.x.7"));
    assertNull(Version.parse("3.2.1").preRelease());
  }

  @DataProvider
  public Object[][] invalid() {
    return new Object[][]{
        {"1.0"}, {"1"}, {"01.0.0"}, {"1.00.0"}, {"1.0.0."}, {"a.b.c"}, {"1.0.0-"},
        {"1.0.0-01"},          // numeric pre-release identifier with leading zero
        {"1.0.0-beta..1"},     // empty identifier
        {"1.0.0+build"},       // build metadata is rejected by design
        {"1.0.0-rc.1+build"},  // build metadata is rejected by design
        {" 1.0.0"}, {"1.0.0 "}, {""}, {"v1.0.0"},
    };
  }

  @Test(dataProvider = "invalid")
  public void parse_invalid(String value) {
    assertThrows(IllegalArgumentException.class, () -> Version.parse(value));
  }

  @Test
  public void precedence_semverOrgChain() {
    // The exact chain from semver.org section 11, plus numeric-vs-numeric ordering
    List<String> expected = List.of(
        "1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta",
        "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0",
        "1.2.0", "1.10.0", "2.0.0");
    List<Version> shuffled = new ArrayList<>(List.of(
        Version.parse("1.10.0"), Version.parse("1.0.0-beta.11"), Version.parse("2.0.0"),
        Version.parse("1.0.0-alpha.1"), Version.parse("1.0.0"), Version.parse("1.0.0-rc.1"),
        Version.parse("1.0.0-alpha.beta"), Version.parse("1.0.0-beta.2"), Version.parse("1.2.0"),
        Version.parse("1.0.0-beta"), Version.parse("1.0.0-alpha")));
    List<Version> sorted = shuffled.stream().sorted().toList();
    assertEquals(sorted.stream().map(Version::toString).toList(), expected);
  }

  @Test
  public void precedence_details() {
    assertTrue(Version.parse("1.0.0-1").compareTo(Version.parse("1.0.0-2")) < 0);      // numeric vs numeric
    assertTrue(Version.parse("1.0.0-2").compareTo(Version.parse("1.0.0-10")) < 0);     // numeric, not lexical
    assertTrue(Version.parse("1.0.0-9").compareTo(Version.parse("1.0.0-a")) < 0);      // numeric < alphanumeric
    assertTrue(Version.parse("1.0.0-alpha").compareTo(Version.parse("1.0.0-alpha.1")) < 0); // prefix < longer
    assertEquals(Version.parse("1.0.0-beta.1").compareTo(Version.parse("1.0.0-beta.1")), 0);
  }

  @Test
  public void toString_roundTrips() {
    assertEquals(Version.parse("1.36.3").toString(), "1.36.3");
    assertEquals(Version.parse("2.0.0-beta.1").toString(), "2.0.0-beta.1");
  }
}
